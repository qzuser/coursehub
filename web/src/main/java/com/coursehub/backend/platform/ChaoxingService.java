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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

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
                } catch (Exception e) {
                    status = "统计失败：" + e.getClass().getSimpleName();
                }
            }
            rows.add(new CourseRow("chaoxing", c.courseId, c.title, total, done, status));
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
        List<Backend.HomeworkItem> out = new ArrayList<>();
        try {
            reloadCookies();
            List<CourseRow> rows = courses(false);
            int ci = 0;
            for (CourseRow r : rows) {
                ci++;
                CourseInfo ci0 = findInfo(r.key());
                if (ci0 == null) continue;
                String pointUrl = "https://mooc2-ans.chaoxing.com/mooc2-ans/mycourse/studentcourse?courseid="
                        + ci0.courseId() + "&clazzid=" + ci0.clazzId() + "&cpi=" + ci0.cpi() + "&ut=s";
                try {
                    Http.Resp pr = http.get(pointUrl);
                    Document doc = Jsoup.parse(pr.body());
                    // 作业 = cards 里 workid 类型且未完成的任务点（不涉及视频）
                    for (Element li : doc.select("div.chapter_unit li")) {
                        Element div = li.selectFirst("div[id]");
                        if (div == null || !div.attr("id").matches("cur\\d{1,20}")) continue;
                        Element jobCount = li.selectFirst("input.knowledgeJobCount");
                        if (jobCount == null) continue;  // 没有待完成任务点的章节跳过
                        String knowId = "";
                        Element cb = li.selectFirst("input[type=checkbox][value]");
                        if (cb != null) knowId = cb.attr("value");
                        if (knowId.isEmpty()) continue;
                        Element titleEl = li.selectFirst("a.clicktitle");
                        String chapterTitle = titleEl == null ? div.attr("id") : titleEl.text().strip();
                        try {
                            String cardsUrl = "https://mooc1.chaoxing.com/mooc-ans/knowledge/cards?clazzid="
                                    + ci0.clazzId() + "&courseid=" + ci0.courseId() + "&knowledgeid=" + knowId
                                    + "&ut=s&cpi=" + ci0.cpi() + "&v=2025-0424-1038-3&mooc2=1&num=0";
                            Http.Resp cr = http.get(cardsUrl);
                            for (String hw : pendingWorks(cr.body())) {
                                String key = "cx:" + ci0.courseId() + ":" + knowId + ":" + hw;
                                out.add(new Backend.HomeworkItem("chaoxing", r.name(),
                                        chapterTitle + " · " + hw, "待完成", ci, key));
                            }
                        } catch (Exception e) {
                            backend.log("dim", chapterTitle + " 作业展开失败：" + e.getMessage());
                        }
                    }
                } catch (Exception e) {
                    backend.log("warn", r.name() + " 章节扫描失败：" + e.getMessage());
                }
            }
        } catch (Exception e) {
            backend.log("err", "学习通作业扫描失败：" + e.getMessage());
        }
        return out;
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
            if (Boolean.TRUE.equals(card.get("isPassed"))) continue;
            Map<String, Object> prop = Json.obj(card.get("property"));
            String title = Json.str(prop, "title");
            if (title.isEmpty()) title = Json.str(prop, "name");
            if (title.isEmpty()) title = "测验";
            String workid = Json.str(prop, "workid");
            out.add(title + (workid.isEmpty() ? "" : " [" + workid.substring(0, Math.min(8, workid.length())) + "]"));
        }
        return out;
    }

    /** 从课程 key（courseId）反查 CourseInfo（重新拉一次列表，简单可靠）。 */
    private CourseInfo findInfo(String key) {
        try {
            String body = "courseType=1&courseFolderId=0&query=&superstarClass=0";
            Http.Resp r = http.postForm(LIST_URL, body, Map.of("Referer", LIST_REFERER));
            for (CourseInfo c : decodeCourseList(r.body())) {
                if (c.courseId().equals(key)) return c;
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
                         String attDurationEnc) {}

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
                    if (!type.isEmpty()) out.add(new CXJob(type, jobid, objectid, oi, jtoken, mid, aid,
                            play, name, rt, vface, attDur, attEnc));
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

    /**
     * 上报一次视频进度——严格照搬打包项目 api/base.py video_progress_log。
     * 返回 [isPassed(0/1), httpStatus]。
     * 参数：rt 三级回退（job.rt → otherinfo 的 -rt_([1d]) → 遍历 0.9/1），
     * 每次请求带 _t 时间戳，非空时附加 videoFaceCaptureEnc/attDuration/attDurationEnc。
     */
    private int[] videoProgressLog(CXJob job, String courseId, String clazzId, String cpi,
                                   String dtoken, long duration, long playingTime, String userid,
                                   int isdrag) throws Exception {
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
            Http.Resp rr = http.get(u, Map.of("Referer", VIDEO_REFERER));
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

            // 1) 瞬时完成尝试（playingTime=duration, isdrag=4，照上游）
            int[] r = videoProgressLog(job, courseId, clazzId, cpi, dtoken, duration, duration, userid, 4);
            if (r[0] == 1) {
                backend.log("info", "任务瞬间完成: " + job.name());
                return true;
            }

            // 2) 心跳上报：模拟播放推进，每累积 30~90s 上报一次，2s 一步
            long lastLogTime = playTime;
            long waitTime = 30 + (long)(Math.random() * 60);
            int forbiddenRetry = 0, maxForbiddenRetry = 2;
            for (int tick = 0; tick < 3000 && playTime < duration; tick++) {
                Thread.sleep(2000); // 上报限速，避免验证码：2s 一次
                playTime = Math.min(duration, playTime + 2);
                if (playTime - lastLogTime >= waitTime || playTime == duration) {
                    r = videoProgressLog(job, courseId, clazzId, cpi, dtoken, duration, playTime, userid, 3);
                    if (r[1] == 403) {
                        if (forbiddenRetry >= maxForbiddenRetry) {
                            backend.log("warn", "403重试失败，跳过：" + job.name());
                            return false;
                        }
                        forbiddenRetry++;
                        Thread.sleep(2000 + (long)(Math.random() * 2000));
                        Map<String, Object> refreshed = refreshVideoStatus(job, fid);
                        if (!refreshed.isEmpty() && !Json.str(refreshed, "dtoken").isEmpty()) {
                            dtoken = Json.str(refreshed, "dtoken");
                            duration = Json.num(refreshed, "duration", (int) Math.min(duration, Integer.MAX_VALUE));
                            continue;
                        }
                        return false;
                    }
                    if (r[0] == 1) {
                        backend.log("info", "任务完成: " + job.name());
                        return true;
                    }
                    waitTime = 30 + (long)(Math.random() * 60);
                    lastLogTime = playTime;
                }
            }
            // 结尾再确认一次（isdrag=3，照上游心跳）
            r = videoProgressLog(job, courseId, clazzId, cpi, dtoken, duration, duration, userid, 3);
            return r[0] == 1;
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
        int donePoints = 0, totalPoints = 0;
        for (CourseRow row : rows) {
            CourseInfo ci0 = findInfo(row.key());
            if (ci0 == null) { cb.accept(row.name(), 100, "跳过：找不到课程信息"); continue; }
            backend.log("dim", "刷课诊断 " + row.name() + " clazzId=" + ci0.clazzId() + " cpi=" + ci0.cpi());
            List<CXPoint> points = cxPoints(ci0.courseId(), ci0.clazzId(), ci0.cpi());
            List<CXPoint> pending = new ArrayList<>();
            for (CXPoint p : points) if (!p.finished()) pending.add(p);
            backend.log("info", "刷课诊断 " + row.name() + "：章节 " + points.size() + " 个，待刷 " + pending.size() + " 个");
            cb.accept(row.name(), 0, "待刷 " + pending.size() + " 章节");
            int pi = 0;
            for (CXPoint p : pending) {
                pi++;
                totalPoints++;
                List<CXJob> cjobs = getJobs(ci0.courseId(), ci0.clazzId(), ci0.cpi(), p.id());
                backend.log("dim", "章节 " + p.title() + " 任务点 " + cjobs.size() + " 个");
                boolean ok = true;
                for (CXJob j : cjobs) {
                    boolean r;
                    if (j.type().equals("video") || j.type().equals("live")) r = studyVideo(j, ci0.courseId(), ci0.clazzId(), ci0.cpi());
                    else if (j.type().equals("document") || j.type().equals("read")) r = studySimple(j, ci0.courseId(), ci0.clazzId(), p.id());
                    else r = true; // workid 等跳过（作业另算）
                    if (!r) ok = false;
                    Thread.sleep(200);
                }
                if (ok) donePoints++;
                cb.accept(row.name(), (int) (pi * 100.0 / Math.max(1, pending.size())),
                        p.title() + (ok ? " ✓" : " 部分未完成"));
            }
        }
        cb.accept("完成", 100, "学习通刷课结束 " + donePoints + "/" + totalPoints + " 章节");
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
     * 刷课进度（快速口径：只用 studentcourse 一次请求，不逐章节展开 cards）。
     * 学习通章节 HTML 自带 input.knowledgeJobCount（该章节任务点数量，含视频/PPT/PDF/直播），
     * 以及 span.bntHoverTips 的"已完成"标记。据此统计：
     *  - total = 各章节 knowledgeJobCount 之和（因此 PPT/PDF 都算进实际任务数）
     *  - done  = 已完成章节的 knowledgeJobCount 之和
     * workid（作业）不计入刷课进度，另由作业扫描处理。
     * 这样每门课只发一次请求，扫描快、不卡。
     */
    private int[] decodeVideoProgress(String html, String courseId, String clazzId, String cpi) {
        Document doc = Jsoup.parse(html);
        int total = 0, done = 0;
        for (Element unit : doc.select("div.chapter_unit")) {
            for (Element li : unit.select("li")) {
                Element div = li.selectFirst("div[id]");
                if (div == null || !div.attr("id").matches("cur\\d{1,20}")) continue;
                // 任务点数量：knowledgeJobCount（平台口径，含 ppt/pdf 等），缺省 1
                int jobCount = 1;
                Element jc = li.selectFirst("input.knowledgeJobCount");
                if (jc != null) {
                    try { jobCount = Math.max(1, Integer.parseInt(jc.attr("value").trim())); }
                    catch (Exception ignored) {}
                }
                total += jobCount;
                Element tips = li.selectFirst("span.bntHoverTips");
                if (tips != null && tips.text().contains("已完成")) done += jobCount;
                else if (li.selectFirst("div.catalog_state.icon_yiwanc") != null) done += jobCount;
            }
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
