package com.coursehub.backend.platform;

import com.coursehub.backend.core.*;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.select.Elements;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/**
 * 学习通服务（Java 实现）。列课程走 courselistdata（返回 HTML，jsoup 解析）。
 * 协议细节来自上游 GPL 源码 api/base.py + api/decode.py。
 */
public final class ChaoxingService implements PlatformService, HomeworkScanner {
    private static final String LIST_URL =
            "https://mooc2-ans.chaoxing.com/mooc2-ans/visit/courselistdata";
    private static final String LIST_REFERER =
            "https://mooc2-ans.chaoxing.com/mooc2-ans/visit/interaction?moocDomain=https://mooc1-1.chaoxing.com/mooc-ans";
    private static final String INTERACTION_URL =
            "https://mooc2-ans.chaoxing.com/mooc2-ans/visit/interaction";

    private final Backend backend;
    private final Http http = new Http();

    /** 视频级实时进度回调（由 WebServer 刷课时设置；桌面端不设则为空）。(name, pct, playedSec, durationSec) */
    private static volatile java.util.function.BiConsumer<String, String> VIDEO_PROGRESS = null;
    public static void setVideoProgressSink(java.util.function.BiConsumer<String, String> sink) { VIDEO_PROGRESS = sink; }
    /** 通知 UI 某视频已完成（从并发列表移除）。 */
    private static void emitVideoDone(String name, long duration) {
        if (VIDEO_PROGRESS == null) return;
        VIDEO_PROGRESS.accept("done", Json.stringify(Json.map(
                "name", name, "pct", 100, "played", duration, "duration", duration)));
    }

    public ChaoxingService(Backend backend) {
        this.backend = backend;
        reloadCookies();
    }

    private void reloadCookies() {
        try {
            Path p = backend.profiles().current().stateDir().resolve("chaoxing_cookies.txt");
            if (!Files.exists(p)) return;
            String text = Profiles.read(p).trim();
            // 格式：k=v;k=v;...（值里的 = 保留，用 split("=", 2)）
            for (String part : text.split(";")) {
                String s = part.trim();
                if (s.isEmpty()) continue;
                String[] kv = s.split("=", 2);
                if (kv.length == 2) http.setCookie(kv[0].trim(), kv[1].trim());
            }
        } catch (Exception e) {
            backend.log("warn", "学习通 cookie 读取失败：" + e.getMessage());
        }
    }

    @Override public String key() { return "chaoxing"; }
    @Override public String label() { return "学习通"; }

    @Override
    public boolean loggedIn() {
        try {
            return backend.profiles().loginStatus().chaoxing();
        } catch (Exception e) {
            return false;
        }
    }

    @Override
    public List<CourseRow> courses(boolean deep) throws Exception {
        reloadCookies();
        if (http.cookie("_uid").isEmpty() && http.cookie("UID").isEmpty()) {
            throw new IllegalStateException("学习通还没登录（缺少 _uid）");
        }

        String body = "courseType=1&courseFolderId=0&query=&superstarClass=0";
        Http.Resp main = http.postForm(LIST_URL, body, Map.of("Referer", LIST_REFERER));
        if (!main.ok() || isLoginPage(main.body())) {
            throw new IllegalStateException("学习通 cookie 已失效（返回登录页）");
        }
        List<CourseInfo> infos = decodeCourseList(main.body());

        // 文件夹里的课程（不带 Referer，照源码）
        try {
            Http.Resp inter = http.get(INTERACTION_URL);
            List<String> folders = decodeFolders(inter.body());
            for (String fid : folders) {
                String fb = "courseType=1&courseFolderId=" + fid + "&query=&superstarClass=0";
                Http.Resp fr = http.postForm(LIST_URL, fb, Map.of());
                infos.addAll(decodeCourseList(fr.body()));
            }
        } catch (Exception e) {
            backend.log("warn", "学习通文件夹读取失败：" + e.getMessage());
        }

        List<CourseRow> rows = new ArrayList<>();
        java.util.Set<String> seenCourse = new java.util.HashSet<>(); // 主列表+文件夹可能重复同一课程
        for (CourseInfo c : infos) {
            if (!seenCourse.add(c.courseId)) continue;
            int total = 0, done = 0;
            String status = "待统计";
            if (deep) {
                try {
                    String pointUrl = "https://mooc2-ans.chaoxing.com/mooc2-ans/mycourse/studentcourse?courseid="
                            + c.courseId + "&clazzid=" + c.clazzId + "&cpi=" + c.cpi + "&ut=s";
                    Http.Resp pr = http.get(pointUrl);
                    // 只统计"可刷的视频/文档"，作业(workid)不计入刷课进度
                    int[] stat = decodeVideoProgress(pr.body(), c.courseId, c.clazzId, c.cpi);
                    total = stat[0]; done = stat[1];
                    status = (total > 0 && done >= total) ? "视频已完成"
                            : (total > 0 ? "待刷视频 " + (total - done) : "无视频任务");
                    // 无视频任务的课程（实为嵌入题目/纯测验）不放课程列表，归到作业扫描
                    if (total == 0) {
                        backend.log("dim", "课程跳过（无视频任务，归作业）：" + c.title);
                        continue;
                    }
                } catch (Exception e) {
                    status = "统计失败：" + e.getClass().getSimpleName();
                }
            }
            rows.add(new CourseRow("chaoxing", c.courseId, c.title, total, done, status,
                    Map.of("clazzId", c.clazzId, "cpi", c.cpi)));
        }
        return rows;
    }

    /** 作业扫描：学习通章节里未完成的"任务点"就是待做测验。 */
    /** 登录态探测：courselistdata 一次，返回 VALID/EXPIRED/NONE。 */
    public Profiles.LoginState verifyLogin() {
        reloadCookies();
        if (http.cookie("_uid").isEmpty() && http.cookie("UID").isEmpty()) return Profiles.LoginState.NONE;
        try {
            String body = "courseType=1&courseFolderId=0&query=&superstarClass=0";
            Http.Resp r = http.postForm(LIST_URL, body, Map.of("Referer", LIST_REFERER));
            if (r.ok() && !isLoginPage(r.body())) return Profiles.LoginState.VALID;
            return Profiles.LoginState.EXPIRED;
        } catch (Exception e) {
            return Profiles.LoginState.EXPIRED;
        }
    }

    @Override
    public List<Backend.HomeworkItem> scanHomework() {
        List<Backend.HomeworkItem> out = Collections.synchronizedList(new ArrayList<>());
        // 章节展开并发（每章 num=0..6），大幅缩短扫描时间
        ExecutorService pool = Executors.newFixedThreadPool(6, r -> {
            Thread t = new Thread(r, "cx-hw-scan"); t.setDaemon(true); return t;
        });
        try {
            reloadCookies();
            List<CourseRow> rows = courses(false); // 含 clazzId/cpi 的 extra
            int ci = 0;
            List<Future<?>> futures = new ArrayList<>();
            for (CourseRow r : rows) {
                final int courseIdx = ++ci;
                // 直接用 courses() 已解析的 clazzId/cpi，不再 findInfo 重复拉列表
                String clazzId = r.extra("clazzId"), cpi = r.extra("cpi");
                if (clazzId.isEmpty() || cpi.isEmpty()) {
                    CourseInfo ci0 = findInfo(r.key());
                    if (ci0 == null) continue;
                    clazzId = ci0.clazzId(); cpi = ci0.cpi();
                }
                final String fClazz = clazzId, fCpi = cpi;
                try {
                    String pointUrl = "https://mooc2-ans.chaoxing.com/mooc2-ans/mycourse/studentcourse?courseid="
                            + r.key() + "&clazzid=" + clazzId + "&cpi=" + cpi + "&ut=s";
                    Http.Resp pr = http.get(pointUrl);
                    Document doc = Jsoup.parse(pr.body());
                    // 作业 = cards 里 workid 类型且未完成的任务点（不涉及视频）
                    for (Element li : doc.select("div.chapter_unit li")) {
                        Element div = li.selectFirst("div[id]");
                        if (div == null || !div.attr("id").matches("cur\\d{1,20}")) continue;
                        String knowId = div.attr("id").substring(3);
                        Element titleEl = li.selectFirst("a.clicktitle");
                        final String chapterTitle = titleEl == null ? div.attr("id") : titleEl.text().strip();
                        final String fKnow = knowId;
                        futures.add(pool.submit(() -> {
                            try {
                                String cardsBase = "https://mooc1.chaoxing.com/mooc-ans/knowledge/cards?clazzid="
                                        + fClazz + "&courseid=" + r.key() + "&knowledgeid=" + fKnow
                                        + "&ut=s&cpi=" + fCpi + "&v=2025-0424-1038-3&mooc2=1&num=";
                                java.util.Set<String> seenHw = new java.util.HashSet<>();
                                for (String num : new String[]{"0", "1", "2", "3", "4", "5", "6"}) {
                                    Http.Resp cr = http.get(cardsBase + num);
                                    for (String hw : pendingWorks(cr.body())) {
                                        if (!seenHw.add(hw)) continue;
                                        String key = "cx:" + r.key() + ":" + fKnow + ":" + hw;
                                        out.add(new Backend.HomeworkItem("chaoxing", r.name(),
                                                chapterTitle + " · " + hw, "待完成", courseIdx, key));
                                    }
                                }
                            } catch (Exception e) {
                                backend.log("dim", chapterTitle + " 作业展开失败：" + e.getMessage());
                            }
                        }));
                    }
                } catch (Exception e) {
                    backend.log("warn", r.name() + " 章节扫描失败：" + e.getMessage());
                }
            }
            for (Future<?> f : futures) {
                try { f.get(60, java.util.concurrent.TimeUnit.SECONDS); }
                catch (Exception ignored) {}
            }
        } catch (Exception e) {
            backend.log("err", "学习通作业扫描失败：" + e.getMessage());
        } finally {
            pool.shutdownNow();
        }
        return new ArrayList<>(out);
    }

    /** 从 cards HTML 的 mArg 里列出未完成的 workid 作业标题。 */
    private java.util.List<String> pendingWorks(String cardsHtml) {
        java.util.List<String> out = new ArrayList<>();
        Matcher m = Pattern.compile("mArg\\s*=\\s*(\\{.*?\\});", Pattern.DOTALL).matcher(cardsHtml);
        if (!m.find()) return out;
        Map<String, Object> marg = Json.obj(Json.parse(m.group(1)));
        for (Object o : Json.arr(marg.get("attachments"))) {
            Map<String, Object> card = Json.obj(o);
            String type = Json.str(card, "type").toLowerCase();
            if (!type.equals("workid")) continue;
            if (isPassed(card.get("isPassed"))) continue;
            Map<String, Object> prop = Json.obj(card.get("property"));
            String title = Json.str(prop, "title");
            if (title.isEmpty()) title = Json.str(prop, "name");
            if (title.isEmpty()) title = "测验";
            // 上游：jobid 可能在 card.jobid / property._jobid / property.workid
            String workid = Json.str(prop, "workid");
            if (workid.isEmpty()) workid = Json.str(card, "jobid");
            if (workid.isEmpty()) workid = Json.str(prop, "_jobid");
            out.add(title + (workid.isEmpty() ? "" : " [" + workid.substring(0, Math.min(8, workid.length())) + "]"));
        }
        return out;
    }

    /** 从课程 key（courseId）反查 CourseInfo；含主列表 + 文件夹，避免文件夹课程被跳过。 */
    private CourseInfo findInfo(String key) {
        try {
            String body = "courseType=1&courseFolderId=0&query=&superstarClass=0";
            Http.Resp r = http.postForm(LIST_URL, body, Map.of("Referer", LIST_REFERER));
            for (CourseInfo c : decodeCourseList(r.body())) {
                if (c.courseId().equals(key)) return c;
            }
            // 文件夹里的课程
            Http.Resp inter = http.get(INTERACTION_URL);
            for (String fid : decodeFolders(inter.body())) {
                String fb = "courseType=1&courseFolderId=" + fid + "&query=&superstarClass=0";
                Http.Resp fr = http.postForm(LIST_URL, fb, Map.of());
                for (CourseInfo c : decodeCourseList(fr.body())) {
                    if (c.courseId().equals(key)) return c;
                }
            }
        } catch (Exception ignored) {}
        return null;
    }

    /** 章节任务点。 */
    private record CXPoint(String id, String title, boolean finished) {}
    /** 任务点里的具体 job。 */
    private record CXJob(String type, String jobid, String objectid, String otherinfo,
                         String jtoken, String mid, String aid, long playTime,
                         String name, String rt, String videoFaceCaptureEnc, String attDuration,
                         String attDurationEnc, String workInfo) {}

    /** 取某门课章节列表（studentcourse HTML）。 */
    private List<CXPoint> cxPoints(String courseId, String clazzId, String cpi) throws Exception {
        String url = "https://mooc2-ans.chaoxing.com/mooc2-ans/mycourse/studentcourse?courseid="
                + courseId + "&clazzid=" + clazzId + "&cpi=" + cpi + "&ut=s";
        Http.Resp r = http.get(url);
        Document doc = Jsoup.parse(r.body());
        List<CXPoint> out = new ArrayList<>();
        for (Element unit : doc.select("div.chapter_unit")) {
            for (Element li : unit.select("li")) {
                Element div = li.selectFirst("div[id]");
                if (div == null || !div.attr("id").matches("cur\\d{1,20}")) continue;
                String id = div.attr("id").substring(3); // 去 cur 前缀
                Element titleEl = li.selectFirst("a.clicktitle");
                String title = titleEl == null ? id : titleEl.text().strip();
                Element tips = li.selectFirst("span.bntHoverTips");
                boolean finished = tips != null && tips.text().contains("已完成");
                out.add(new CXPoint(id, title, finished));
            }
        }
        return out;
    }

    /** 展开章节卡片里的任务点（knowledge/cards mArg）。 */
    private List<CXJob> getJobs(String courseId, String clazzId, String cpi, String pointId) {
        List<CXJob> out = new ArrayList<>();
        String base = "https://mooc1.chaoxing.com/mooc-ans/knowledge/cards?clazzid=" + clazzId
                + "&courseid=" + courseId + "&knowledgeid=" + pointId
                + "&ut=s&cpi=" + cpi + "&v=2025-0424-1038-3&mooc2=1&num=";
        for (String num : new String[]{"0", "1", "2", "3", "4", "5", "6"}) {
            try {
                Http.Resp r = http.get(base + num);
                String body = r.body().replace(" ", "");
                Matcher m = Pattern.compile("mArg=\\{(.*?)\\};", Pattern.DOTALL).matcher(body);
                if (!m.find()) continue;
                Map<String, Object> marg = Json.obj(Json.parse("{" + m.group(1) + "}"));
                Map<String, Object> defaults = Json.obj(marg.get("defaults"));
                String defKtoken = Json.str(defaults, "ktoken");
                String defKnow = Json.str(defaults, "knowledgeid");
                for (Object o : Json.arr(marg.get("attachments"))) {
                    Map<String, Object> card = Json.obj(o);
                    if (Boolean.TRUE.equals(card.get("isPassed"))) continue;
                    String type = Json.str(card, "type").toLowerCase();
                    Map<String, Object> prop = Json.obj(card.get("property"));
                    String jobid = Json.str(card, "jobid");
                    if (jobid.isEmpty()) jobid = Json.str(prop, "jobid");
                    String objectid = Json.str(prop, "objectid");
                    if (objectid.isEmpty()) objectid = Json.str(card, "objectId");
                    String oi = Json.str(card, "otherInfo");
                    // 上游：otherInfo 里可能带 &courseId，取 & 前第一段（屎山兼容）
                    int amp = oi.indexOf('&');
                    if (amp >= 0) oi = oi.substring(0, amp);
                    String jtoken = Json.str(card, "jtoken");
                    if (jtoken.isEmpty()) jtoken = Json.str(prop, "jtoken");
                    String mid = Json.str(card, "mid");
                    String aid = Json.str(card, "aid");
                    String name = Json.str(prop, "name");
                    if (name.isEmpty()) name = Json.str(prop, "title");
                    String rt = Json.str(prop, "rt");
                    String vface = Json.str(card, "videoFaceCaptureEnc");
                    String attDur = Json.str(card, "attDuration");
                    String attEnc = Json.str(card, "attDurationEnc");
                    long play = 0;
                    try { play = Long.parseLong(Json.str(card, "playTime")); } catch (Exception ignored) {}
                    String workInfo = "";
                    if (type.equals("workid")) {
                        workInfo = Json.stringify(Json.map("enc", Json.str(card, "enc"),
                                "ktoken", defKtoken, "knowledgeid", defKnow,
                                "workid", Json.str(prop, "workid")));
                    }
                    if (!type.isEmpty()) out.add(new CXJob(type, jobid, objectid, oi, jtoken, mid, aid,
                            play, name, rt, vface, attDur, attEnc, workInfo));
                }
            } catch (Exception ignored) {}
        }
        return out;
    }

    /** 视频签名 MD5（学习通 get_enc）。 */
    private static String cxEnc(String clazzId, String userid, String jobid, String objectId,
                                long playingSec, long durationSec) {
        String raw = "[" + clazzId + "][" + userid + "][" + jobid + "][" + objectId + "]["
                + (playingSec * 1000) + "][d_yHJ!$pdA~5][" + (durationSec * 1000) + "][0_" + durationSec + "]";
        try {
            java.security.MessageDigest md = java.security.MessageDigest.getInstance("MD5");
            byte[] d = md.digest(raw.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (byte b : d) sb.append(String.format("%02x", b & 0xff));
            return sb.toString();
        } catch (Exception e) { return ""; }
    }

    /** 视频上报 referer（上游 gc.VIDEO_HEADERS）。 */
    private static final String VIDEO_REFERER =
            "https://mooc1.chaoxing.com/ananas/modules/video/index.html?v=2025-0725-1842";

    /** 视频上报限速：上游 video_log_limiter=RateLimiter(2)+random_max=2，防验证码风控。 */
    private static final RateLimiter VIDEO_LOG_LIMITER = new RateLimiter(2);

    /**
     * 上报一次视频进度——严格照搬打包项目 api/base.py video_progress_log。
     * 返回 [isPassed(0/1), httpStatus]。
     * 参数：rt 三级回退（job.rt → otherinfo 的 -rt_([1d]) → 遍历 0.9/1），
     * 每次请求带 _t 时间戳，非空时附加 videoFaceCaptureEnc/attDuration/attDurationEnc。
     */
    private int[] videoProgressLog(CXJob job, String courseId, String clazzId, String cpi,
                                   String dtoken, long duration, long playingTime, String userid,
                                   int isdrag) throws Exception {
        // 上游 679 行：video_log_limiter.limit_rate(random_time=True, random_max=2)
        VIDEO_LOG_LIMITER.limitRate(true, 2);
        String enc = cxEnc(clazzId, userid, job.jobid(), job.objectid(), playingTime, duration);
        String base = "https://mooc1.chaoxing.com/mooc-ans/multimedia/log/a/" + cpi + "/" + dtoken
                + "?clazzId=" + clazzId + "&playingTime=" + playingTime + "&duration=" + duration
                + "&clipTime=0_" + duration + "&objectId=" + job.objectid()
                + "&otherInfo=" + enc(job.otherinfo()) + "&courseId=" + courseId
                + "&jobid=" + job.jobid() + "&userid=" + userid + "&isdrag=" + isdrag
                + "&view=pc&enc=" + enc + "&dtype=Video";
        StringBuilder url = new StringBuilder(base);
        // 上游：非空才附加
        if (!job.videoFaceCaptureEnc().isEmpty())
            url.append("&videoFaceCaptureEnc=").append(enc(job.videoFaceCaptureEnc()));
        if (!job.attDuration().isEmpty())
            url.append("&attDuration=").append(enc(job.attDuration()));
        if (!job.attDurationEnc().isEmpty())
            url.append("&attDurationEnc=").append(enc(job.attDurationEnc()));

        // rt 三级回退
        String rt = job.rt();
        if (rt.isEmpty()) {
            Matcher rm = Pattern.compile("-rt_([1d])").matcher(job.otherinfo());
            if (rm.find()) rt = "d".equals(rm.group(1)) ? "0.9" : "1";
        }
        java.util.List<String> rts = rt.isEmpty()
                ? java.util.List.of("0.9", "1")
                : java.util.List.of(rt);
        int[] last = new int[]{0, 0};
        for (String r : rts) {
            String u = url + "&rt=" + r + "&_t=" + System.currentTimeMillis();
            // 对齐上游：session 全局 UA(Chrome/118)+sec-ch-ua，视频请求额外 Referer
            Http.Resp rr = http.get(u, Map.of(
                    "Referer", VIDEO_REFERER,
                    "User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/118.0.0.0 Safari/537.36",
                    "sec-ch-ua", "\"Chromium\";v=\"118\", \"Google Chrome\";v=\"118\", \"Not=A?Brand\";v=\"99\"",
                    "sec-ch-ua-mobile", "?0",
                    "sec-ch-ua-platform", "\"Windows\""));
            last[1] = rr.status();
            // 验证码拦截：不误判为普通失败
            if (rr.status() == 200 && (rr.body().contains("验证码") || rr.body().contains("validate"))) {
                backend.log("warn", "视频上报遇到验证码拦截：" + job.name());
                continue;
            }
            if (rr.status() == 200) {
                boolean passed = isPassed(Json.obj(Json.parse(rr.body())).get("isPassed"));
                return new int[]{passed ? 1 : 0, 200};
            }
            if (rr.status() == 403) {
                // 上游：403 时尝试下一个 rt
                continue;
            }
            break;
        }
        return last;
    }

    /** 刷新视频元数据（dtoken/duration），403 时重取。 */
    private Map<String, Object> refreshVideoStatus(CXJob job, String fid) {
        try {
            Http.Resp st = http.get("https://mooc1.chaoxing.com/ananas/status/" + job.objectid()
                    + "?k=" + fid + "&flag=normal", Map.of("Referer", VIDEO_REFERER));
            Map<String, Object> so = Json.obj(Json.parse(st.body()));
            if (st.status() == 200 && "success".equalsIgnoreCase(Json.str(so, "status"))) return so;
        } catch (Exception e) {
            backend.log("dim", "刷新视频状态失败：" + e.getMessage());
        }
        return Map.of();
    }

    /**
     * 刷单个视频任务：对齐上游 study_video —— 先瞬时完成尝试，
     * 未过则按播放进度心跳上报（每 2s 一次限速），403 刷新 dtoken 恢复。
     */
    private boolean studyVideo(CXJob job, String courseId, String clazzId, String cpi) {
        String userid = http.cookie("_uid");
        if (userid.isEmpty()) userid = http.cookie("UID");
        String fid = http.cookie("fid");
        if (fid.isEmpty()) fid = "1024";
        try {
            Map<String, Object> info = refreshVideoStatus(job, fid);
            if (info.isEmpty()) return false;
            long duration = Json.num(info, "duration", 0);
            if (duration <= 0) return false;
            String dtoken = Json.str(info, "dtoken");
            long playTime = job.playTime() / 1000;
            backend.log("info", "开始任务: " + (job.name().isEmpty() ? job.objectid() : job.name())
                    + ", 总时长: " + duration + "s, 已进行: " + playTime + "s");

            // 对齐 XueXiTong-Plus _study_video（1282-1316）：
            // 开头按平台记录的 play_time 上报，不再一上来就报 duration 伪造"瞬间完成"。
            long lastLogTime = 0;
            long waitTime = 30 + (long)(Math.random() * 60);
            long lastIter = System.currentTimeMillis();
            long deadline = System.currentTimeMillis() + Math.max(10*60*1000L, duration*2000L);
            int forbiddenRetry = 0, maxForbiddenRetry = 2;
            int[] r = videoProgressLog(job, courseId, clazzId, cpi, dtoken, duration, playTime, userid, 3);
            if (r[0] == 1) {
                emitVideoDone(job.name(), duration);
                backend.log("info", "平台确认已完成（按已记录进度 " + playTime + "/" + duration + "s）：" + job.name());
                return true;
            }
            if (r[1] != 200 && r[1] != 403) return false;
            // 平台记录已到结尾但未确认：先报一次结尾 isdrag=4，仍不行则从头重新观看（XXT 1303-1312）
            if (playTime >= duration - 5) {
                r = videoProgressLog(job, courseId, clazzId, cpi, dtoken, duration, duration, userid, 4);
                if (r[0] == 1) { emitVideoDone(job.name(), duration);
                    backend.log("info", "平台确认已完成（结尾复核）：" + job.name()); return true; }
                backend.log("warn", "平台记录已到结尾但未确认，从头重新观看：" + job.name());
                playTime = 0;
                lastIter = System.currentTimeMillis();
            }
            lastLogTime = playTime;

            int endConfirmTries = 0;
            while (true) {
                if (System.currentTimeMillis() > deadline) { backend.log("warn", "视频上报达到时限：" + job.name()); return false; }
                if (playTime - lastLogTime >= waitTime || playTime == duration) {
                    boolean atEnd = playTime >= duration;
                    // XXT 1332：结尾 isdrag=4，播放中 isdrag=0（不是 3）
                    int drag = atEnd ? 4 : 0;
                    r = videoProgressLog(job, courseId, clazzId, cpi, dtoken, duration, playTime, userid, drag);
                    if (r[1] == 403) {
                        if (forbiddenRetry >= maxForbiddenRetry) {
                            backend.log("warn", "403重试失败，跳过：" + job.name());
                            return false;
                        }
                        forbiddenRetry++;
                        backend.log("warn", "出现403报错, 正在尝试刷新会话状态 (第" + forbiddenRetry + "次)");
                        Thread.sleep(2000 + (long)(Math.random() * 2000));
                        // 上游 _recover_after_forbidden：先 update_cookies 再刷状态
                        reloadCookies();
                        Map<String, Object> refreshed = refreshVideoStatus(job, fid);
                        if (!refreshed.isEmpty() && !Json.str(refreshed, "dtoken").isEmpty()) {
                            dtoken = Json.str(refreshed, "dtoken");
                            duration = Json.num(refreshed, "duration", (int) Math.min(duration, Integer.MAX_VALUE));
                            Object pt = refreshed.get("playTime");
                            if (pt != null) playTime = Json.num(refreshed, "playTime", (int) Math.min(playTime, Integer.MAX_VALUE));
                            backend.log("dim", "刷新令牌: " + dtoken + ", 时长: " + duration + ", 播放: " + playTime);
                            continue;
                        }
                        backend.log("warn", "会话恢复失败，cookie 可能过期需重新扫码：" + job.name());
                        return false;
                    }
                    if (r[0] == 1) {
                        emitVideoDone(job.name(), duration);
                        backend.log("info", "任务完成: " + job.name());
                        return true;
                    }
                    // XXT 1405-1409：到结尾仍未确认，有限次复核后标记未确认退出（不无限循环）
                    if (atEnd) {
                        endConfirmTries++;
                        if (endConfirmTries >= 3) {
                            backend.log("warn", "视频已到结尾，平台暂未确认（补漏时再试）：" + job.name());
                            return false;
                        }
                    } else endConfirmTries = 0;
                    waitTime = 30 + (long)(Math.random() * 60);
                    lastLogTime = playTime;
                }
                // 上游 936-938：dt = (now - last_iter) * speed；play_time = min(duration, play_time + dt)
                long now = System.currentTimeMillis();
                double dt = (now - lastIter) / 1000.0; // speed 固定 1.0（学习通不允许倍速，上游此场景也是 1.0）
                lastIter = now;
                playTime = Math.min(duration, (long)(playTime + dt));
                if (VIDEO_PROGRESS != null) {
                    int vp = (int) (duration > 0 ? Math.min(100, playTime * 100 / duration) : 0);
                    VIDEO_PROGRESS.accept("video", Json.stringify(Json.map(
                            "name", job.name(), "pct", vp, "played", playTime, "duration", duration)));
                }
                Thread.sleep(1000); // 上游 gc.THRESHOLD=1s
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        } catch (Exception e) {
            backend.log("dim", "视频上报异常：" + e.getMessage());
            return false;
        }
    }

    /** 文档/阅读任务：GET 一下即完成。 */
    private boolean studySimple(CXJob job, String courseId, String clazzId, String pointId) {
        try {
            String url;
            if (job.type().equals("document")) {
                String know = pointId;
                Matcher km = Pattern.compile("nodeId_(.*?)-").matcher(job.otherinfo());
                if (km.find()) know = km.group(1);
                url = "https://mooc1.chaoxing.com/ananas/job/document?jobid=" + job.jobid()
                        + "&knowledgeid=" + know + "&courseid=" + courseId + "&clazzid=" + clazzId
                        + "&jtoken=" + job.jtoken() + "&_dc=" + System.currentTimeMillis();
            } else {
                url = "https://mooc1.chaoxing.com/ananas/job/readv2?jobid=" + job.jobid()
                        + "&knowledgeid=" + pointId + "&jtoken=" + job.jtoken()
                        + "&courseid=" + courseId + "&clazzid=" + clazzId;
            }
            return http.get(url).status() == 200;
        } catch (Exception e) { return false; }
    }

    @Override
    public void brush(List<CourseRow> rows, ProgressFn cb) throws Exception {
        reloadCookies();
        BrushProfile prof = BrushProfile.of("chaoxing");
        final int jobs = Math.max(1, prof.jobs(backend.configSafe()));
        backend.log("info", "学习通刷课：并发 " + jobs + " 线程（来自设置），倍速固定 1.0");
        // 答题能力：题库 + 手动题库 + AI（对标 XueXiTong-Plus）
        com.coursehub.backend.core.Config acfg = backend.configSafe();
        String bankToken = acfg == null ? "" : acfg.get("question_bank", "token", "");
        java.nio.file.Path sdir;
        try { sdir = backend.profiles().current().stateDir(); }
        catch (Exception e) { sdir = backend.profiles().profilesDir().resolve("default").resolve("state"); }
        BankClient bank = new BankClient(bankToken, sdir, acfg == null || acfg.getBool("question_bank", "enabled", true));
        com.coursehub.backend.core.ManualBank manual = new com.coursehub.backend.core.ManualBank(backend.root());
        AiAnswerClient ai = new AiAnswerClient(acfg == null ? new com.coursehub.backend.core.Config(backend.root().resolve("web-data").resolve("config.ini")) : acfg, backend::log);
        WorkAnswerService answerSvc = new WorkAnswerService(http, bank, ai, manual, backend::log);
        // 并发进度计数（线程安全）
        final java.util.concurrent.atomic.AtomicInteger doneAcc = new java.util.concurrent.atomic.AtomicInteger(0);
        final java.util.concurrent.atomic.AtomicInteger totalAcc = new java.util.concurrent.atomic.AtomicInteger(0);
        final java.util.concurrent.atomic.AtomicInteger finishedAcc = new java.util.concurrent.atomic.AtomicInteger(0);
        ExecutorService pool = Executors.newFixedThreadPool(jobs, r -> {
            Thread t = new Thread(r, "cx-brush"); t.setDaemon(true); return t;
        });
        try {
            for (CourseRow row : rows) {
                CourseInfo ci0 = findInfo(row.key());
                if (ci0 == null) { cb.accept(row.name(), 100, "跳过：找不到课程信息"); continue; }
                List<CXPoint> points = cxPoints(ci0.courseId(), ci0.clazzId(), ci0.cpi());
                List<CXPoint> pending = new ArrayList<>();
                for (CXPoint p : points) if (!p.finished()) pending.add(p);
                backend.log("info", "刷课诊断 " + row.name() + "：章节 " + points.size() + " 个，待刷 " + pending.size() + " 个（" + jobs + " 线程并发）");
                cb.accept(row.name(), 0, "待刷 " + pending.size() + " 章节（" + jobs + " 线程）");
                totalAcc.addAndGet(pending.size());
                final int pendingTotal = Math.max(1, pending.size());
                List<java.util.concurrent.Future<?>> futures = new ArrayList<>();
                for (CXPoint p : pending) {
                    futures.add(pool.submit(() -> {
                        try {
                            List<CXJob> cjobs = getJobs(ci0.courseId(), ci0.clazzId(), ci0.cpi(), p.id());
                            boolean ok = true;
                            int studyJobs = 0; // 真正要刷的视频/文档任务点数
                            for (CXJob j : cjobs) {
                                boolean r;
                                if (j.type().equals("video") || j.type().equals("live")) {
                                    studyJobs++;
                                    r = studyVideo(j, ci0.courseId(), ci0.clazzId(), ci0.cpi());
                                } else if (j.type().equals("document") || j.type().equals("read")) {
                                    studyJobs++;
                                    r = studySimple(j, ci0.courseId(), ci0.clazzId(), p.id());
                                } else if (j.type().equals("workid")) {
                                    // 章节检测：题库 → 手动 → AI 自动答题（对标 XXT study_work）
                                    studyJobs++;
                                    Map<String, Object> wi = Json.obj(Json.parse(j.workInfo().isEmpty() ? "{}" : j.workInfo()));
                                    r = answerSvc.answer(ci0.courseId(), ci0.clazzId(), ci0.cpi(),
                                            Json.str(wi, "knowledgeid", p.id()), Json.str(wi, "ktoken"),
                                            j.jobid(), Json.str(wi, "enc"), j.name(), Json.str(wi, "workid"));
                                } else {
                                    continue; // 其它类型忽略
                                }
                                if (!r) ok = false;
                                Thread.sleep(200);
                            }
                            // 纯题目章节（无视频/文档任务点）：直接跳过，不算完成也不报未完成
                            if (studyJobs == 0) {
                                int done = finishedAcc.incrementAndGet();
                                cb.accept(row.name(), (int) (done * 100.0 / pendingTotal),
                                        p.title() + "（纯题目，见作业页）[" + done + "/" + pendingTotal + "]");
                                return;
                            }
                            if (ok) doneAcc.incrementAndGet();
                            int done = finishedAcc.incrementAndGet();
                            cb.accept(row.name(), (int) (done * 100.0 / pendingTotal),
                                    p.title() + (ok ? " ✓" : " 部分未完成") + " [" + done + "/" + pendingTotal + "]");
                        } catch (Exception e) {
                            int done = finishedAcc.incrementAndGet();
                            backend.log("warn", "章节 " + p.title() + " 失败：" + e.getMessage());
                            cb.accept(row.name(), (int) (done * 100.0 / pendingTotal), p.title() + " 失败");
                        }
                    }));
                }
                // 等本章节所有任务完成，再处理下一门课
                for (java.util.concurrent.Future<?> f : futures) {
                    try { f.get(); } catch (Exception e) { /* 子任务内部已记录 */ }
                }
                finishedAcc.set(0);
            }
            cb.accept("完成", 100, "学习通刷课结束 " + doneAcc.get() + "/" + totalAcc.get() + " 章节（" + jobs + " 线程）");
        } finally {
            pool.shutdownNow();
        }
    }

    private static boolean isLoginPage(String html) {
        String l = html.toLowerCase(java.util.Locale.ROOT);
        // 精确匹配登录页标记；裸 "login" 会误伤课程页里的 JavaScript / 链接。
        return html.contains("passport2.chaoxing.com")
                || l.contains("id=\"login\"")
                || l.contains("class=\"login")
                || l.contains("/fanyalogin")
                || l.contains("name=\"uname\"")
                || l.contains("name=\"password\"");
    }

    /** 解析 courselistdata 返回的 HTML：div.course。 */
    private List<CourseInfo> decodeCourseList(String html) {
        List<CourseInfo> out = new ArrayList<>();
        Document doc = Jsoup.parse(html);
        Elements divs = doc.select("div.course");
        Pattern cpiP = Pattern.compile("cpi=(.*?)&");
        for (Element div : divs) {
            if (!div.select("a.not-open-tip").isEmpty() || !div.select("div.not-open-tip").isEmpty()) continue;
            try {
                Element clazz = div.selectFirst("input.clazzId");
                Element course = div.selectFirst("input.courseId");
                Element a = div.selectFirst("a");
                Element name = div.selectFirst("span.course-name");
                if (clazz == null || course == null || a == null || name == null) continue;
                String href = a.attr("href");
                Matcher m = cpiP.matcher(href);
                String cpi = m.find() ? m.group(1) : "";
                String title = name.hasAttr("title") ? name.attr("title") : name.text();
                out.add(new CourseInfo(
                        course.attr("value"),
                        clazz.attr("value"),
                        cpi,
                        title.strip()
                ));
            } catch (Exception ignored) {}
        }
        return out;
    }

    private List<String> decodeFolders(String html) {
        List<String> out = new ArrayList<>();
        Document doc = Jsoup.parse(html);
        for (Element li : doc.select("ul.file-list > li")) {
            String fid = li.attr("fileid");
            if (!fid.isEmpty()) out.add(fid);
        }
        return out;
    }

    /**
     * 刷课进度（只统计视频/PPT/PDF/直播，排除题目 workid）。
     * 已完成章节用 knowledgeJobCount 快速计；未完成章节展开 cards 按附件真实类型统计，
     * 这样 mixed 课程里嵌入的题目不会被算成"待刷视频"，也不会让进度永远刷不完。
     * 未完成章节并发展开，避免串行太慢。
     */
    private int[] decodeVideoProgress(String html, String courseId, String clazzId, String cpi) {
        Document doc = Jsoup.parse(html);
        // 先收集章节 + 是否已完成
        java.util.List<Element[]> chapters = new java.util.ArrayList<>();
        for (Element unit : doc.select("div.chapter_unit")) {
            for (Element li : unit.select("li")) {
                Element div = li.selectFirst("div[id]");
                if (div == null || !div.attr("id").matches("cur\\d{1,20}")) continue;
                chapters.add(new Element[]{li, div});
            }
        }
        final int[] total = {0}, done = {0};
        ExecutorService pool = Executors.newFixedThreadPool(4, r -> {
            Thread t = new Thread(r, "cx-progress"); t.setDaemon(true); return t;
        });
        java.util.List<Future<?>> futures = new java.util.ArrayList<>();
        for (Element[] ch : chapters) {
            Element li = ch[0];
            Element tips = li.selectFirst("span.bntHoverTips");
            boolean finished = (tips != null && tips.text().contains("已完成"))
                    || li.selectFirst("div.catalog_state.icon_yiwanc") != null;
            if (finished) {
                // 已完成：整章按任务点数计（题目也已完成，计入无妨）
                int jc = jobCount(li);
                total[0] += jc; done[0] += jc;
                continue;
            }
            // 未完成：展开 cards 数真实视频任务点（并发）
            Element cb = li.selectFirst("input[type=checkbox][value]");
            final String knowId = cb == null ? "" : cb.attr("value");
            futures.add(pool.submit(() -> {
                int[] stat = countStudyJobs(courseId, clazzId, cpi, knowId);
                synchronized (total) { total[0] += stat[0]; done[0] += stat[1]; }
            }));
        }
        for (Future<?> f : futures) {
            try { f.get(20, java.util.concurrent.TimeUnit.SECONDS); }
            catch (Exception e) { /* 单章超时不影响整体 */ }
        }
        pool.shutdownNow();
        return new int[]{total[0], done[0]};
    }

    /** 章节任务点数（knowledgeJobCount，缺省 1）。 */
    private int jobCount(Element li) {
        Element jc = li.selectFirst("input.knowledgeJobCount");
        if (jc != null) {
            try { return Math.max(1, Integer.parseInt(jc.attr("value").trim())); }
            catch (Exception ignored) {}
        }
        return 1;
    }

    /** 展开章节 cards，统计 video/document/live 任务点总数与完成数（排除 workid 题目）。 */
    private int[] countStudyJobs(String courseId, String clazzId, String cpi, String knowId) {
        if (knowId.isEmpty()) return new int[]{0, 0};
        int total = 0, done = 0;
        java.util.Set<String> seen = new java.util.HashSet<>();
        String base = "https://mooc1.chaoxing.com/mooc-ans/knowledge/cards?clazzid=" + clazzId
                + "&courseid=" + courseId + "&knowledgeid=" + knowId + "&ut=s&cpi=" + cpi
                + "&v=2025-0424-1038-3&mooc2=1&num=";
        for (String num : new String[]{"0", "1", "2", "3", "4", "5", "6"}) {
            try {
                Http.Resp cr = http.get(base + num);
                Matcher m = Pattern.compile("mArg\\s*=\\s*(\\{.*?\\});", Pattern.DOTALL).matcher(cr.body());
                if (!m.find()) continue;
                Map<String, Object> marg = Json.obj(Json.parse(m.group(1)));
                for (Object o : Json.arr(marg.get("attachments"))) {
                    Map<String, Object> card = Json.obj(o);
                    String type = Json.str(card, "type").toLowerCase();
                    if (!type.equals("video") && !type.equals("document") && !type.equals("live")) continue; // 排除题目
                    String jobid = Json.str(card, "jobid");
                    if (jobid.isEmpty()) jobid = Json.str(Json.obj(card.get("property")), "objectid");
                    String key = jobid + "|" + Json.str(card, "objectId") + "|" + type;
                    if (!seen.add(key)) continue;
                    total++;
                    if (isPassed(card.get("isPassed"))) done++;
                }
            } catch (Exception ignored) {}
        }
        return new int[]{total, done};
    }

    /** isPassed 宽松判定：服务端可能返回 boolean / "true" / "1" / 1。 */
    private boolean isPassed(Object v) {
        if (v == null) return false;
        if (v instanceof Boolean b) return b;
        if (v instanceof Number n) return n.intValue() == 1;
        String s = String.valueOf(v);
        return s.equalsIgnoreCase("true") || s.equals("1");
    }

    /** cards HTML 里 video/document/live 的完成比例（0.0~1.0）；无视频任务点返回 0。 */
    private double videoPassedRatio(String cardsHtml) {
        Matcher m = Pattern.compile("mArg\\s*=\\s*(\\{.*?\\});", Pattern.DOTALL).matcher(cardsHtml);
        if (!m.find()) return 0;
        Map<String, Object> marg = Json.obj(Json.parse(m.group(1)));
        int videoTotal = 0, videoPassed = 0;
        for (Object o : Json.arr(marg.get("attachments"))) {
            Map<String, Object> card = Json.obj(o);
            String type = Json.str(card, "type").toLowerCase();
            if (type.equals("video") || type.equals("document") || type.equals("live")) {
                videoTotal++;
                if (isPassed(card.get("isPassed"))) videoPassed++;
            }
        }
        return videoTotal > 0 ? (double) videoPassed / videoTotal : 0;
    }

    /** 从 cards HTML 的 mArg 里解析 attachments；video/document 是否全部 isPassed。 */
    private boolean videosAllPassed(String cardsHtml) {
        Matcher m = Pattern.compile("mArg\\s*=\\s*(\\{.*?\\});", Pattern.DOTALL).matcher(cardsHtml);
        if (!m.find()) return false;
        Map<String, Object> marg = Json.obj(Json.parse(m.group(1)));
        List<Object> atts = Json.arr(marg.get("attachments"));
        int videoTotal = 0, videoPassed = 0;
        for (Object o : atts) {
            Map<String, Object> card = Json.obj(o);
            String type = Json.str(card, "type").toLowerCase();
            if (type.equals("video") || type.equals("document") || type.equals("live")) {
                videoTotal++;
                if (isPassed(card.get("isPassed"))) videoPassed++;
            }
            // workid 类型（作业）完全忽略
        }
        return videoTotal > 0 && videoPassed >= videoTotal;
    }

    /** 旧版统计（含作业，已弃用）：保留备用。 */
    private int[] decodePoint(String html) {
        Document doc = Jsoup.parse(html);
        int total = 0, done = 0;
        for (Element unit : doc.select("div.chapter_unit")) {
            for (Element li : unit.select("li")) {
                Element div = li.selectFirst("div[id]");
                if (div == null) continue;
                String id = div.attr("id");
                if (!id.matches("cur\\d{1,20}")) continue;
                total++;
                Element tips = li.selectFirst("span.bntHoverTips");
                if (tips != null && tips.text().contains("已完成")) done++;
            }
        }
        return new int[]{total, done};
    }

    private static String enc(String s) {
        return java.net.URLEncoder.encode(s == null ? "" : s, StandardCharsets.UTF_8);
    }

    private record CourseInfo(String courseId, String clazzId, String cpi, String title) {}
}
