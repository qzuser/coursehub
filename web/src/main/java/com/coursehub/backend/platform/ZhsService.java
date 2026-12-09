package com.coursehub.backend.platform;

import com.coursehub.backend.core.*;
import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 智慧树服务（Java 实现）。四条课程线：知到(加密) / Hike(明文) / AI(加密) / polymas(明文JSON)。
 * 协议来自 zhs/src/zhs/api/encrypted_query.py + coursehub courses.py。
 */
public final class ZhsService implements PlatformService, HomeworkScanner, HomeworkDoer {
    private static final String BASE = "https://onlineservice-api.zhihuishu.com";
    private static final String STUDY = "https://studyservice-api.zhihuishu.com";
    private static final String HIKE = "https://hikeservice.zhihuishu.com";
    private static final String PASSPORT = "https://passport.zhihuishu.com";
    private static final String HOMEWORK = "https://studentexam-api.zhihuishu.com";
    private static final String POLYMAS_HOST = "https://cloudapi.polymas.com";
    private static final String POLYMAS = POLYMAS_HOST + "/student-course/student/index/teacherQueryStudentCourse";

    private static final String IV = "1g3qqdh4jvbskb9x";
    private static final String HOME_KEY = "7q9oko0vqb3la20r";
    private static final String VIDEO_KEY = "azp53h0kft7qi78q";
    private static final String AI_KEY = "hw2fdlwcj4cs1mx7";
    private static final String EXAM_KEY = "onbfhdyvz8x7otrp";

    private static final Map<String, String> COMMON_HEADERS = Map.of(
            "Origin", "https://studyh5.zhihuishu.com",
            "Referer", "https://studyh5.zhihuishu.com/",
            "Accept-Language", "zh-CN,zh;q=0.9,en;q=0.8"
    );

    private final Backend backend;
    private final Http http = new Http();
    private final Aes homeCipher = new Aes(HOME_KEY, IV);
    private final Aes videoCipher = new Aes(VIDEO_KEY, IV);
    private final Aes aiCipher = new Aes(AI_KEY, IV);
    private final Aes examCipher = new Aes(EXAM_KEY, IV);
    private boolean ssoDone = false;

    public ZhsService(Backend backend) {
        this.backend = backend;
        reloadCookies();
    }

    private void reloadCookies() {
        try {
            Path p = backend.profiles().current().stateDir().resolve("cookies.json");
            if (!Files.exists(p)) return;
            http.loadCookies(Profiles.read(p));
            // 从 CASLOGC 解 uuid，注入 exitRecod_{uuid}=2
            String uuid = parseUuid();
            if (!uuid.isEmpty()) http.setCookie("exitRecod_" + uuid, "2");
        } catch (Exception e) {
            backend.log("warn", "智慧树 cookie 读取失败：" + e.getMessage());
        }
    }

    /** CASLOGC = URL编码的 JSON，取 uuid。 */
    private String parseUuid() {
        try {
            String logc = http.cookie("CASLOGC");
            if (logc.isEmpty()) return "";
            String decoded = java.net.URLDecoder.decode(logc, StandardCharsets.UTF_8);
            Object o = Json.parse(decoded);
            return Json.str(Json.obj(o), "uuid");
        } catch (Exception e) {
            return "";
        }
    }

    @Override public String key() { return "zhs"; }
    @Override public String label() { return "智慧树"; }

    @Override
    public boolean loggedIn() {
        try { return backend.profiles().loginStatus().zhs(); }
        catch (Exception e) { return false; }
    }

    @Override
    public List<CourseRow> courses(boolean deep) throws Exception {
        reloadCookies();
        List<CourseRow> rows = new ArrayList<>();
        // 1) 知到
        try { rows.addAll(listZhidao()); }
        catch (Exception e) { backend.log("warn", "知到课程读取失败：" + e.getMessage()); }
        // 2) Hike
        try { rows.addAll(listHike()); }
        catch (Exception e) { backend.log("warn", "Hike 课程读取失败：" + e.getMessage()); }
        // 3) AI 智慧课程
        try { rows.addAll(listAi()); }
        catch (Exception e) { backend.log("warn", "AI 课程读取失败：" + e.getMessage()); }
        // 4) polymas AI 智课
        try { rows.addAll(listPolymas()); }
        catch (Exception e) { backend.log("warn", "polymas 课程读取失败：" + e.getMessage()); }
        // deep：逐门课统计章节/视频进度
        if (deep) {
            for (CourseRow row : rows) {
                try {
                    String kind = row.extra("kind");
                    int[] stat = switch (kind) {
                        case "zhidao" -> statZhidao(row);
                        case "hike" -> statHike(row);
                        case "polymas" -> statPolymas(row);
                        default -> null;
                    };
                    if (stat != null) {
                        row.setTotal(stat[0]);
                        row.setDone(stat[1]);
                        row.setStatus((stat[0] > 0 && stat[1] >= stat[0]) ? "已完成"
                                : (stat[0] > 0 ? "待刷 " + (stat[0] - stat[1]) : "无视频"));
                    }
                } catch (Exception e) {
                    row.setStatus("统计失败：" + e.getClass().getSimpleName());
                    backend.log("warn", row.name() + " 统计失败：" + e.getMessage());
                }
            }
        }
        return rows;
    }

    /** 知到 deep：queryStuyInfo 按 watchState 统计已看视频数。 */
    private int[] statZhidao(CourseRow row) throws Exception {
        String rac = row.extra("rac");
        if (rac.isEmpty()) return new int[]{0, 0};
        // videolist（加密）拿全部视频
        String body = encryptedForm("{\"recruitAndCourseId\":\"" + rac + "\"}", videoCipher);
        Http.Resp vr = http.postForm(STUDY + "/gateway/t/v1/learning/videolist", body, COMMON_HEADERS);
        Map<String, Object> vo = Json.obj(Json.parse(vr.body()));
        Map<String, Object> vdata = Json.obj(vo.get("data"));
        List<VideoInfo> videos = collectVideos(vdata.get("videoChapterDtos"), rac);
        int total = videos.size();
        if (total == 0) return new int[]{0, 0};
        // 真实 watchState 来自 queryStuyInfo（videolist 原始不带）
        Map<String, Boolean> states = queryWatchState(videos, row.extra("recruitId"));
        int done = 0;
        for (VideoInfo v : videos) if (states.getOrDefault(v.videoId(), v.done())) done++;
        return new int[]{total, done};
    }

    @SuppressWarnings("unchecked")
    /** 收集视频 ID + 是否已看。lesson 有 small 用 small，否则用 lesson 自身。 */
    private void collectVideoIds(Object chapters, List<String> ids, List<Boolean> dones) {
        for (Object chObj : Json.arr(chapters)) {
            Map<String, Object> ch = Json.obj(chObj);
            for (Object lessonObj : Json.arr(ch.get("videoLessons"))) {
                Map<String, Object> lesson = Json.obj(lessonObj);
                List<Object> smalls = Json.arr(lesson.get("videoSmallLessons"));
                if (smalls.isEmpty()) {
                    // 没有子视频：lesson 自身就是一个视频任务
                    String vid = Json.str(lesson, "videoId");
                    if (!vid.isEmpty() && !vid.equals("0")) {
                        ids.add(vid);
                        dones.add(Json.num(lesson, "isStudiedLesson", 0) == 1
                                || Json.num(lesson, "watchState", 0) == 1);
                    }
                } else {
                    for (Object smallObj : smalls) {
                        Map<String, Object> small = Json.obj(smallObj);
                        String vid = Json.str(small, "videoId");
                        if (!vid.isEmpty() && !vid.equals("0")) {
                            ids.add(vid);
                            dones.add(Json.num(small, "watchState", 0) == 1);
                        }
                    }
                }
            }
        }
    }

    /** 视频任务详情（刷课用）。entryId=small lesson 的 id（上报 raw_ev 第3项）。 */
    private record VideoInfo(String videoId, String entryId, String lessonId, String chapterId,
                             int videoSec, boolean done, String racId) {}

    /** 展开 videolist 的 videoChapterDtos → 完整 VideoInfo 列表。 */
    private List<VideoInfo> collectVideos(Object chapters, String rac) {
        List<VideoInfo> out = new ArrayList<>();
        for (Object chObj : Json.arr(chapters)) {
            Map<String, Object> ch = Json.obj(chObj);
            String chapterId = Json.str(ch, "id");
            for (Object lessonObj : Json.arr(ch.get("videoLessons"))) {
                Map<String, Object> lesson = Json.obj(lessonObj);
                String lessonId = Json.str(lesson, "id");
                List<Object> smalls = Json.arr(lesson.get("videoSmallLessons"));
                if (smalls.isEmpty()) {
                    String vid = Json.str(lesson, "videoId");
                    if (!vid.isEmpty() && !vid.equals("0")) {
                        // 单视频课：Python 造的 small.id=0，lessonVideoIds 传空
                        out.add(new VideoInfo(vid, "0", lessonId, chapterId,
                                Json.num(lesson, "videoSec", 0),
                                Json.num(lesson, "watchState", 0) == 1
                                        || Json.num(lesson, "isStudiedLesson", 0) == 1, rac));
                    }
                } else {
                    for (Object smallObj : smalls) {
                        Map<String, Object> small = Json.obj(smallObj);
                        String vid = Json.str(small, "videoId");
                        if (!vid.isEmpty() && !vid.equals("0")) {
                            out.add(new VideoInfo(vid,
                                    Json.str(small, "id", Json.str(lesson, "id")),
                                    Json.str(small, "lessonId", lessonId),
                                    Json.str(small, "chapterId", chapterId),
                                    Json.num(small, "videoSec", 0),
                                    Json.num(small, "watchState", 0) == 1, rac));
                        }
                    }
                }
            }
        }
        return out;
    }

    /** 调 queryStuyInfo 拿真实 watchState，返回 videoId→是否完成。 */
    private Map<String, Boolean> queryWatchState(List<VideoInfo> videos, String recruitId) {
        Map<String, Boolean> out = new LinkedHashMap<>();
        if (videos.isEmpty()) return out;
        StringBuilder lessonIds = new StringBuilder("[");
        StringBuilder videoIds = new StringBuilder("[");
        java.util.Set<String> seenLesson = new java.util.LinkedHashSet<>();
        boolean first = true;
        for (VideoInfo v : videos) {
            if (!v.lessonId().isEmpty() && !v.lessonId().equals("0") && seenLesson.add(v.lessonId())) {
                if (!first) lessonIds.append(", ");
                lessonIds.append(v.lessonId()); first = false;
            }
        }
        first = true;
        for (VideoInfo v : videos) {
            if (!v.entryId().isEmpty() && !v.entryId().equals("0")) {
                if (!first) videoIds.append(", ");
                videoIds.append(v.entryId()); first = false;
            }
        }
        lessonIds.append("]"); videoIds.append("]");
        String payload = "{\"lessonIds\": " + lessonIds + ", \"lessonVideoIds\": " + videoIds
                + ", \"recruitId\": " + (recruitId.isEmpty() ? "0" : recruitId) + "}";
        try {
            Map<String, Object> o = zhidaoQuery(STUDY + "/gateway/t/v1/learning/queryStuyInfo", payload);
            Map<String, Object> d = Json.obj(o.get("data"));
            Map<String, Object> lv = Json.obj(d.get("lv"));
            Map<String, Object> ls = Json.obj(d.get("lesson"));
            for (VideoInfo v : videos) {
                Map<String, Object> st = Json.obj(lv.get(v.entryId()));
                if (st.isEmpty()) st = Json.obj(ls.get(v.lessonId()));
                int watch = Json.num(st, "watchState", 0);
                out.put(v.videoId(), watch == 1);
            }
        } catch (Exception e) {
            backend.log("warn", "queryStuyInfo 失败：" + e.getMessage());
        }
        return out;
    }

    /** Hike deep：资源树 studyTime >= totalTime*0.91。 */
    private int[] statHike(CourseRow row) throws Exception {
        String cid = row.extra("courseId");
        if (cid.isEmpty()) return new int[]{0, 0};
        String url = "https://studyresources.zhihuishu.com/studyResources/stuResouce/queryResourceMenuTree?courseId="
                + cid + "&_=" + System.currentTimeMillis();
        Http.Resp r = http.get(url, COMMON_HEADERS);
        Object root = Json.parse(r.body());
        // 树结构不固定，递归找所有含 studyTime/totalTime 的节点
        int[] acc = new int[]{0, 0};
        countHikeNodes(root, acc);
        return acc;
    }

    @SuppressWarnings("unchecked")
    private void countHikeNodes(Object node, int[] acc) {
        if (node instanceof Map<?, ?>) {
            Map<String, Object> m = (Map<String, Object>) node;
            double total = Json.num(m, "totalTime", 0);
            if (total > 0) {
                acc[0]++;
                double study = Json.num(m, "studyTime", 0);
                if (study >= total * 0.91) acc[1]++;
            }
            for (Object v : m.values()) countHikeNodes(v, acc);
        } else if (node instanceof List<?>) {
            for (Object v : (List<Object>) node) countHikeNodes(v, acc);
        }
    }

    /** 知到：POST share/queryShareCourseInfo，AES(home_key) 加密。 */
    private List<CourseRow> listZhidao() throws Exception {
        List<CourseRow> out = new ArrayList<>();
        int page = 1, total = 0;
        do {
            String data = "{\"status\":0,\"pageNo\":" + page + ",\"pageSize\":5}";
            String body = encryptedForm(data, homeCipher);
            Http.Resp r = http.postForm(
                    BASE + "/gateway/t/v1/student/course/share/queryShareCourseInfo",
                    body, COMMON_HEADERS);
            Object root = Json.parse(r.body());
            Map<String, Object> o = Json.obj(root);
            int code = Json.num(o, "code", -1);
            if (code == -12) throw new IllegalStateException("需要验证码（-12）");
            if (code != 200) throw new IllegalStateException("接口 code=" + code);
            Map<String, Object> result = Json.obj(o.get("result"));
            if (page == 1) total = Json.num(result, "totalCount", 0);
            for (Object item : Json.arr(result.get("courseOpenDtos"))) {
                Map<String, Object> c = Json.obj(item);
                String name = Json.str(c, "courseName");
                // 接口实际返回字段是 secret（pydantic 模型里 alias=recruitAndCourseId，
                // 但服务端给的是 secret），兼容两者。
                String rac = Json.str(c, "secret");
                if (rac.isEmpty()) rac = Json.str(c, "recruitAndCourseId");
                String cid = extractCourseId(c);
                String recruitId = String.valueOf(Json.num(c, "recruitId", 0));
                Map<String, String> extra = new LinkedHashMap<>();
                extra.put("kind", "zhidao");
                extra.put("rac", rac);
                extra.put("recruitId", recruitId);
                extra.put("courseId", cid);
                out.add(new CourseRow("zhs", rac.isEmpty() ? cid : rac, "[知到] " + name,
                        0, 0, "待统计", extra));
            }
            page++;
        } while ((page - 1) * 5 < total && total > 0);
        return out;
    }

    private String extractCourseId(Map<String, Object> c) {
        int top = Json.num(c, "courseId", 0);
        if (top > 0) return String.valueOf(top);
        Map<String, Object> info = Json.obj(c.get("courseInfo"));
        return String.valueOf(Json.num(info, "courseId", 0));
    }

    /** Hike：GET getMyCourseList，明文，带 uuid + data 时间。 */
    private List<CourseRow> listHike() throws Exception {
        List<CourseRow> out = new ArrayList<>();
        String uuid = parseUuid();
        String now = java.time.Instant.now().toString().replaceAll("(\\.\\d{3})\\d+Z", "$1Z");
        String url = HIKE + "/student/course/aided/getMyCourseList?uuid="
                + enc(uuid) + "&data=" + enc(now) + "&_=" + System.currentTimeMillis();
        Http.Resp r = http.get(url, COMMON_HEADERS);
        Object root = Json.parse(r.body());
        Map<String, Object> o = Json.obj(root);
        Object codeObj = o.get("code");
        if (codeObj != null && Json.num(o, "code", -1) != 200) {
            throw new IllegalStateException("Hike code=" + Json.num(o, "code", -1));
        }
        Map<String, Object> result = Json.obj(o.get("result"));
        for (Object item : Json.arr(result.get("startInngcourseList"))) {
            Map<String, Object> c = Json.obj(item);
            String cid = String.valueOf(Json.num(c, "courseId", 0));
            Map<String, String> extra = new LinkedHashMap<>();
            extra.put("kind", "hike");
            extra.put("courseId", cid);
            out.add(new CourseRow("zhs", cid, "[Hike] " + Json.str(c, "courseName"),
                    0, 0, "待统计", extra));
        }
        return out;
    }

    /** AI 智慧课程：POST queryStudentAICourseList，AES(home_key)，code==0。 */
    private List<CourseRow> listAi() throws Exception {
        List<CourseRow> out = new ArrayList<>();
        String body = encryptedForm("{\"status\":3}", homeCipher);
        Http.Resp r = http.postForm(
                BASE + "/gateway/t/v1/student/queryStudentAICourseList", body, COMMON_HEADERS);
        Map<String, Object> o = Json.obj(Json.parse(r.body()));
        if (Json.num(o, "code", -1) != 0) throw new IllegalStateException("AI code=" + Json.num(o, "code", -1));
        for (Object item : Json.arr(o.get("rt"))) {
            Map<String, Object> c = Json.obj(item);
            String name = Json.str(c, "courseName");
            if (name.isEmpty()) name = "(未命名)";
            String cid = String.valueOf(Json.num(c, "courseId", 0));
            out.add(new CourseRow("zhs", cid, "[AI] " + name, 0, 0, "AI 智课，暂不统计"));
        }
        return out;
    }

    /** polymas：POST 明文 JSON，全量 cookie 跨域发送。 */
    private List<CourseRow> listPolymas() throws Exception {
        List<CourseRow> out = new ArrayList<>();
        String uuid = parseUuid();
        if (uuid.isEmpty()) return out;
        String now = java.time.Instant.now().toString().replaceAll("(\\.\\d{3})\\d+Z", "$1Z");
        String body = "{\"term\":\"\",\"status\":0,\"keyword\":\"\",\"crateCourseType\":\"\","
                + "\"page\":1,\"size\":50,\"allCourse\":true,\"uuid\":\"" + uuid + "\","
                + "\"date\":\"" + now + "\"}";
        Map<String, String> h = new LinkedHashMap<>();
        h.put("Content-Type", "application/json;charset=UTF-8");
        h.put("Origin", "https://hike-teaching-center.polymas.com");
        h.put("Referer", "https://hike-teaching-center.polymas.com/");
        h.put("uuid", uuid);
        // polymas 要全量 cookie（无 domain 匹配）——Http 默认就拼全部，OK
        Http.Resp r = http.postJson(POLYMAS, body, h);
        Map<String, Object> o = Json.obj(Json.parse(r.body()));
        if (!Boolean.TRUE.equals(o.get("success"))) return out;
        Map<String, Object> data = Json.obj(o.get("data"));
        for (Object item : Json.arr(data.get("list"))) {
            Map<String, Object> c = Json.obj(item);
            String name = Json.str(c, "courseName");
            if (name.isEmpty()) name = "(未命名)";
            String cid = Json.str(c, "courseId");   // polymas 的 courseId 是字符串不是数字
            // term 取第一个学期（polymas 的 term 在 terms 数组里）
            int term = 0;
            java.util.List<Object> terms = Json.arr(c.get("terms"));
            if (!terms.isEmpty()) { try { term = Integer.parseInt(String.valueOf(terms.get(0))); } catch (Exception ignored) {} }
            Map<String, String> extra = new LinkedHashMap<>();
            extra.put("kind", "polymas");
            extra.put("courseId", cid);
            extra.put("term", String.valueOf(term));
            extra.put("classId", Json.str(c, "classId"));
            out.add(new CourseRow("zhs", cid, "[AI智课] " + name, 0, 0, "待统计", extra));
        }
        return out;
    }

    /** polymas 通用 POST（明文 JSON + uuid + 全量 cookie）。 */
    private Map<String, Object> polymasPost(String path, String body) throws Exception {
        String uuid = parseUuid();
        Map<String, String> h = new LinkedHashMap<>();
        h.put("Content-Type", "application/json;charset=UTF-8");
        h.put("Origin", "https://hike-teaching-center.polymas.com");
        h.put("Referer", "https://hike-teaching-center.polymas.com/");
        h.put("uuid", uuid);
        Http.Resp r = http.postJson(POLYMAS_HOST + path, body, h);
        Map<String, Object> o = Json.obj(Json.parse(r.body()));
        if (!Boolean.TRUE.equals(o.get("success"))) {
            throw new IllegalStateException("polymas code=" + Json.num(o, "code", -1) + " " + Json.str(o, "msg"));
        }
        return o;
    }

    /** AI 智课统计：resource_tree 数资源 + 已完成的。 */
    private int[] statPolymas(CourseRow row) throws Exception {
        String cid = row.extra("courseId");
        int term = Integer.parseInt(row.extra("term").isEmpty() ? "0" : row.extra("term"));
        if (term == 0) term = polymasTermOf(cid);
        String classId = row.extra("classId").isEmpty() ? polymasClassOf(cid, term) : row.extra("classId");
        String folder = polymasFolder(cid, term);
        if (folder.isEmpty()) return new int[]{0, 0};

        Map<String, Object> tree = polymasPost("/student-course/study/student/resource/queryTree",
                "{\"libraryFolderId\":\"" + folder + "\",\"classId\":\"" + classId
                        + "\",\"courseId\":\"" + cid + "\",\"term\":" + term + "}");
        List<Map<String, Object>> leaves = new ArrayList<>();
        // data 是树根节点数组，直接遍历（Python _walk_leaves 从根开始）
        polymasWalk(tree.get("data"), leaves);
        int total = leaves.size();
        if (total == 0) return new int[]{0, 0};
        int done = 0;
        for (var n : leaves) {
            double rate = Json.num(n, "completePercentage", 0);
            if (Boolean.TRUE.equals(n.get("isFinished")) || rate >= 100.0) done++;
        }
        return new int[]{total, done};
    }

    /** polymas 通用 GET（带 uuid + cookie）。 */
    private Map<String, Object> polymasGet(String path) throws Exception {
        String uuid = parseUuid();
        Map<String, String> h = new LinkedHashMap<>();
        h.put("Origin", "https://hike-teaching-center.polymas.com");
        h.put("Referer", "https://hike-teaching-center.polymas.com/");
        h.put("uuid", uuid);
        Http.Resp r = http.get(POLYMAS_HOST + path, h);
        Map<String, Object> o = Json.obj(Json.parse(r.body()));
        if (!Boolean.TRUE.equals(o.get("success"))) {
            throw new IllegalStateException("polymas code=" + Json.num(o, "code", -1) + " " + Json.str(o, "msg"));
        }
        return o;
    }

    private int polymasTermOf(String cid) throws Exception {
        Map<String, Object> o = polymasGet("/student-course/student/term/list");
        for (Object r : Json.arr(o.get("data"))) {
            Map<String, Object> m = Json.obj(r);
            if (Boolean.TRUE.equals(m.get("isCurrent"))) return Json.num(m, "term", 0);
        }
        List<Object> arr = Json.arr(o.get("data"));
        return arr.isEmpty() ? 0 : Json.num(Json.obj(arr.get(0)), "term", 0);
    }

    private String polymasClassOf(String cid, int term) throws Exception {
        Map<String, Object> o = polymasPost("/student-course/student/classList",
                "{\"courseId\":\"" + cid + "\",\"term\":" + term + "}");
        List<Object> arr = Json.arr(o.get("data"));
        return arr.isEmpty() ? "" : Json.str(Json.obj(arr.get(0)), "classId");
    }

    private String polymasFolder(String cid, int term) throws Exception {
        Map<String, Object> o = polymasGet("/teacher-course/library/course/findStudyLibraryByCourseId?courseId="
                + cid + "&term=" + term);
        return Json.str(o.get("data"));
    }

    /** polymas 资源详情（拿时长）。 */
    private Map<String, Object> polymasDetail(String cid, String folder, String rid, int term) throws Exception {
        return polymasPost("/student-course/study/student/resource/detail",
                "{\"courseId\":\"" + cid + "\",\"libraryFolderId\":\"" + folder
                        + "\",\"resourceId\":\"" + rid + "\",\"term\":" + term + "}");
    }

    /** polymas 上报学习窗口。 */
    private Map<String, Object> polymasReport(String cid, String rid, int start, int end) throws Exception {
        java.text.SimpleDateFormat f = new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss");
        f.setTimeZone(java.util.TimeZone.getTimeZone("Asia/Shanghai"));
        long now = System.currentTimeMillis();
        String body = "{\"startWatchTime\":" + start + ",\"endWatchTime\":" + end
                + ",\"startDate\":\"" + f.format(new java.util.Date(now + start * 1000L))
                + "\",\"endDate\":\"" + f.format(new java.util.Date(now + end * 1000L))
                + "\",\"studyTotalTime\":" + (end - start) + ",\"clientType\":\"Windows\""
                + ",\"courseId\":\"" + cid + "\",\"resourceId\":\"" + rid + "\"}";
        return polymasPost("/student-course/study/student/record/report", body);
    }

    private void polymasWalk(Object nodes, List<Map<String, Object>> out) {
        for (Object n : Json.arr(nodes)) {
            Map<String, Object> m = Json.obj(n);
            if (Json.num(m, "type", 0) == 2) out.add(m);
            polymasWalk(m.get("children"), out);
        }
    }

    /** 加密 form：payload + dateFormate(ms) → AES(cipher) → {secretStr, dateFormate}。 */
    private String encryptedForm(String jsonData, Aes cipher) {
        long ts = System.currentTimeMillis();
        // Python json.dumps 默认带空格：{"status": 0, "pageNo": 1}
        String spaced = jsonData.replace(",", ", ").replace(":", ": ");
        String payload = spaced.substring(0, spaced.length() - 1) + ", \"dateFormate\": " + ts + "}";
        String secret = cipher.encrypt(payload);
        return "secretStr=" + enc(secret) + "&dateFormate=" + ts;
    }

    private static String enc(String s) {
        return URLEncoder.encode(s, StandardCharsets.UTF_8);
    }

    /** 作业域 CAS SSO：passport/cas/login?service=... → 302 ticket → 跟随种 SESSION。 */
    private void examSso() throws Exception {
        if (ssoDone) return;
        reloadCookies();
        String serviceUrl = HOMEWORK + "/studentExam/gateway/t/v1/student/getStudentHomework";
        // Python 直接 f-string 拼接，service 不额外 URL 编码
        String casUrl = PASSPORT + "/cas/login?service=" + serviceUrl;
        Http.Resp r = http.getNoRedirect(casUrl);
        String loc = http.location(r);
        if (r.status() == 302 && loc.contains("ticket=")) {
            http.get(loc);   // 跟随，种 studentexam 域 SESSION
            ssoDone = true;
            backend.log("ok", "作业域 CAS 认证通过");
            return;
        }
        throw new IllegalStateException("作业域 CAS 认证失败（CASTGC 过期，需重新扫码登录）");
    }

    /** 家庭作业查询：exam_key 加密 form（无 dateFormate），检查 status=="200"。 */
    private List<Map<String, Object>> homeworkQuery(String recruitId, String courseId, int flag) {
        String payload = "{\"recruitId\": \"" + recruitId + "\", \"courseId\": " + courseId
                + ", \"flag\": " + flag + ", \"pageSize\": 50, \"pageNum\": 0}";
        String secret = examCipher.encrypt(payload);
        String body = "secretStr=" + enc(secret);
        String url = HOMEWORK + "/studentExam/gateway/t/v1/student/getStudentHomework";
        try {
            Http.Resp r = http.postForm(url, body, COMMON_HEADERS);
            Map<String, Object> o = Json.obj(Json.parse(r.body()));
            String status = Json.str(o, "status");
            if (!"200".equals(status)) {
                backend.log("warn", "作业查询 status=" + status + " " + Json.str(o, "message"));
                return List.of();
            }
            Map<String, Object> rt = Json.obj(o.get("rt"));
            List<Map<String, Object>> out = new ArrayList<>();
            for (Object item : Json.arr(rt.get("studentHomeworkList"))) {
                out.add(Json.obj(item));
            }
            return out;
        } catch (Exception e) {
            backend.log("warn", "作业查询失败：" + e.getMessage());
            return List.of();
        }
    }

    /** 登录态健康探测：视频域 + 作业域 CASTGC。返回 VALID/EXPIRED/NONE。 */
    public Profiles.LoginState verifyLogin() {
        reloadCookies();
        if (http.cookies().isEmpty()) return Profiles.LoginState.NONE;
        // 1) 视频域：videolist 探一次（code==200 为有效）
        boolean videoOk = false;
        try {
            String rac = "";
            List<CourseRow> cs = courses(false);
            if (!cs.isEmpty()) rac = cs.get(0).extra("rac");
            if (!rac.isEmpty()) {
                String body = encryptedForm("{\"recruitAndCourseId\":\"" + rac + "\"}", videoCipher);
                Http.Resp r = http.postForm(STUDY + "/gateway/t/v1/learning/videolist", body, COMMON_HEADERS);
                videoOk = Json.num(Json.obj(Json.parse(r.body())), "code", -1) == 200;
            }
        } catch (Exception ignored) {}
        // 2) 作业域：CASTGC 是否能换 ticket
        boolean examOk = false;
        try {
            String serviceUrl = HOMEWORK + "/studentExam/gateway/t/v1/student/getStudentHomework";
            Http.Resp r = http.getNoRedirect(PASSPORT + "/cas/login?service=" + serviceUrl);
            examOk = (r.status() == 302 && http.location(r).contains("ticket="));
        } catch (Exception ignored) {}
        backend.log("dim", "verifyLogin videoOk=" + videoOk + " examOk=" + examOk
                + " cookies=" + http.cookies().size());
        // 判定：作业域 CASTGC 能换票 = VALID（视频域只是参考，不算必须）
        return examOk ? Profiles.LoginState.VALID
                : (!http.cookies().isEmpty() ? Profiles.LoginState.EXPIRED : Profiles.LoginState.NONE);
    }

    /** 通用作业请求：exam_key 加密 form（无 dateFormate），校验 status=="200"，失败重试1次。 */
    private Map<String, Object> examPost(String path, String payload) throws Exception {
        Exception last = null;
        for (int attempt = 0; attempt < 2; attempt++) {
            try {
                String secret = examCipher.encrypt(payload);
                String body = "secretStr=" + enc(secret);
                Http.Resp r = http.postForm(HOMEWORK + path, body, COMMON_HEADERS);
                Map<String, Object> o = Json.obj(Json.parse(r.body()));
                String status = Json.str(o, "status");
                if (!"200".equals(status)) {
                    throw new IllegalStateException("作业接口 status=" + status + " " + Json.str(o, "message"));
                }
                return Json.obj(o.get("rt"));
            } catch (Exception e) {
                last = e;
                if (attempt == 0) Thread.sleep(1500);
            }
        }
        throw last;
    }

    /** 做一份智慧树作业：doHomework → 题库查答案 → 逐题 saveStudentAnswer → submit。 */
    private boolean doOneHomework(Backend.HomeworkItem hw, BankClient bank, ProgressFn cb,
                                  int idx, int total) {
        String sid = hw.extra("stuExamId");
        String examId = hw.extra("examId");
        String recruitId = hw.extra("recruitId");
        String courseId = hw.extra("courseId");
        if (sid.isEmpty() || examId.isEmpty() || recruitId.isEmpty()) {
            cb.accept(hw.name(), 100, "缺少作业ID，跳过");
            return false;
        }
        try {
            String doPayload = "{\"recruitId\": \"" + recruitId + "\", \"examId\": \"" + examId
                    + "\", \"studentExamId\": \"" + sid + "\", \"schoolId\": \"625\", \"courseId\": " + courseId + "}";
            Map<String, Object> rt = examPost("/studentExam/gateway/t/v1/student/doHomework", doPayload);
            Map<String, Object> base = Json.obj(rt.get("examBase"));
            List<Object> questions = new ArrayList<>();
            for (Object partO : Json.arr(base.get("workExamParts"))) {
                for (Object q : Json.arr(Json.obj(partO).get("questionDtos"))) questions.add(q);
            }
            if (questions.isEmpty()) { cb.accept(hw.name(), 100, "试卷没有题目"); return false; }

            boolean requireAll = backend.configSafe() == null
                    || backend.configSafe().getBool("homework", "require_all", true);
            List<String[]> answers = new ArrayList<>();  // [eid, answer, qtype]
            int missing = 0;
            for (Object qo : questions) {
                Map<String, Object> q = Json.obj(qo);
                String eid = Json.str(q, "eid");
                int qtype = Json.num(Json.obj(q.get("questionType")), "id", Json.num(q, "questionType", 1));
                String title = Json.str(q, "name").replaceAll("<[^>]+>", "");
                List<String> optIds = new ArrayList<>(), optTexts = new ArrayList<>();
                for (Object oo : Json.arr(q.get("questionOptions"))) {
                    Map<String, Object> opt = Json.obj(oo);
                    optIds.add(Json.str(opt, "id"));
                    optTexts.add(Json.str(opt, "content"));
                }
                String raw = bank.query(title, qtype);
                String ans = BankClient.toAnswer(raw, qtype, optIds, optTexts);
                if (ans.isEmpty()) {
                    missing++;
                    cb.accept(hw.name(), (int)(idx*100.0/total), "题目无答案：" + title.substring(0, Math.min(20, title.length())));
                }
                answers.add(new String[]{eid, ans, String.valueOf(qtype)});
            }
            if (requireAll && missing > 0) {
                backend.log("warn", hw.name() + "：" + missing + "/" + questions.size() + " 题无答案，整份跳过（require_all）");
                cb.accept(hw.name(), 100, "跳过：" + missing + " 题无答案");
                return false;
            }

            int saved = 0;
            for (String[] a : answers) {
                if (a[1].isEmpty()) continue;
                String eid = a[0], ans = a[1];
                int qtype = Integer.parseInt(a[2]);
                String answerItem = "{\"examId\":\"" + examId + "\",\"recruitId\":\"" + recruitId
                        + "\",\"stuExamId\":\"" + sid + "\",\"eid\":\"" + eid
                        + "\",\"schoolId\":\"625\",\"deviceId\":\"\",\"examType\":\"\""
                        + ",\"fromType\":3,\"answer\":" + (qtype == 3 ? "\"" + ans + "\"" : ans)
                        + ",\"dataIds\":\"\",\"questionType\":" + qtype + "}";
                String savePayload = "{\"stuExamAnswer\":" + Json.stringify(java.util.List.of(answerItem))
                        + ", \"recruitId\": \"" + recruitId + "\"}";
                examPost("/studentExam/gateway/t/v1/answer/saveStudentAnswer", savePayload);
                saved++;
                Thread.sleep(1200);
            }

            String submitPayload = "{\"recruitId\": \"" + recruitId + "\", \"examId\": \"" + examId
                    + "\", \"stuExamId\": \"" + sid + "\", \"achieveCount\": \"" + saved + "\"}";
            Map<String, Object> subRt = examPost("/studentExam/gateway/t/v1/answer/submit", submitPayload);
            String score = Json.str(subRt, "score");
            cb.accept(hw.name(), 100, "已提交 " + saved + "/" + questions.size() + " 题，得分 " + score);
            backend.log("ok", hw.name() + " 提交成功，得分 " + score);
            return true;
        } catch (Exception e) {
            cb.accept(hw.name(), 100, "失败：" + e.getMessage());
            backend.log("err", hw.name() + " 作业失败：" + e.getMessage());
            return false;
        }
    }

    @Override
    public List<Backend.HomeworkItem> scanForDo() {
        // 复用 scanHomework 的结果（已带完整 extra）
        return scanHomework();
    }

    @Override
    public void doOne(Backend.HomeworkItem hw, ProgressFn cb, int idx, int total) {
        try { examSso(); } catch (Exception e) {
            cb.accept(hw.name(), 100, "作业域认证失败：" + e.getMessage());
            return;
        }
        String token = backend.configSafe() == null ? "" : backend.configSafe().secret("question_bank", "token");
        java.nio.file.Path stateDir;
        try { stateDir = backend.profiles().current().stateDir(); }
        catch (Exception e) { stateDir = backend.profiles().profilesDir().resolve("default").resolve("state"); }
        BankClient bank = new BankClient(token, stateDir);
        doOneHomework(hw, bank, cb, idx, total);
    }

    /** 智慧树作业扫描：SSO → 每门知到课扫 flag=1/2。 */
    @Override
    public List<Backend.HomeworkItem> scanHomework() {
        List<Backend.HomeworkItem> out = new ArrayList<>();
        try {
            examSso();
            // 列知到课程拿 recruitId / courseId
            List<CourseRow> courses = listZhidao();
            int ci = 0;
            for (CourseRow c : courses) {
                ci++;
                String recruitId = c.extra("recruitId");
                String courseId = c.extra("courseId");
                if (recruitId.isEmpty() || courseId.isEmpty()) continue;
                List<Map<String, Object>> items = new ArrayList<>();
                items.addAll(homeworkQuery(recruitId, courseId, 1)); // 未提交
                items.addAll(homeworkQuery(recruitId, courseId, 2)); // 已提交
                for (Map<String, Object> h : items) {
                    String name = Json.str(h, "examName");
                    if (name.isEmpty()) name = Json.str(h, "name");
                    int state = Json.num(h, "state", 1);
                    String label = switch (state) {
                        case 1 -> "未提交"; case 4 -> "已提交"; case 5 -> "已重置";
                        default -> "state=" + state;
                    };
                    String score = Json.str(h, "score");
                    String total = Json.str(h, "totalScore");
                    String detail = (score.isEmpty() ? "—" : score) + "/" + (total.isEmpty() ? "?" : total);
                    String id = Json.str(h, "id");
                    if (id.isEmpty()) id = Json.str(h, "examId");
                    String examId = Json.str(h, "examId");
                    if (examId.isEmpty()) examId = id;
                    String recruitId2 = c.extra("recruitId");
                    if (recruitId2.isEmpty() || recruitId2.equals("0")) {
                        recruitId2 = String.valueOf(Json.num(h, "recruitId", 0));
                    }
                    Map<String, String> hwExtra = new LinkedHashMap<>();
                    hwExtra.put("examId", examId);
                    hwExtra.put("stuExamId", id);
                    hwExtra.put("recruitId", recruitId2);
                    hwExtra.put("courseId", courseId);
                    hwExtra.put("totalScore", total);
                    out.add(new Backend.HomeworkItem("zhs", c.name(), name + " " + detail,
                            label, ci, "zhs:" + courseId + ":" + id, hwExtra));
                }
            }
        } catch (Exception e) {
            backend.log("err", "智慧树作业扫描失败：" + e.getClass().getSimpleName() + ": " + e.getMessage());
        }
        return out;
    }

    /** zhidao 加密查询（video_key + dateFormate，code==0，-12 要验证码）。 */
    private Map<String, Object> zhidaoQuery(String url, String jsonData) throws Exception {
        String body = encryptedForm(jsonData, videoCipher);
        Http.Resp r = http.postForm(url, body, COMMON_HEADERS);
        Map<String, Object> o = Json.obj(Json.parse(r.body()));
        int code = Json.num(o, "code", -999);
        if (code == -12) throw new IllegalStateException("CAPTCHA:需要验证码");
        if (code != 0) throw new IllegalStateException("API code=" + code + " " + Json.str(o, "message"));
        return o;
    }

    /** 预学习令牌：返回 [zwsds(base64 token), server_time]。 */
    private String[] prelearningNote(VideoInfo v, String recruitId, String courseId) throws Exception {
        String data = "{\"ccCourseId\":" + courseId
                + ",\"chapterId\":" + v.chapterId()
                + ",\"isApply\":1"
                + ",\"lessonId\":" + v.lessonId()
                + ",\"lessonVideoId\":" + v.videoId()
                + ",\"recruitId\":" + recruitId
                + ",\"videoId\":" + v.videoId() + "}";
        Map<String, Object> o = zhidaoQuery(STUDY + "/gateway/t/v1/learning/prelearningNote", data);
        Map<String, Object> d = Json.obj(o.get("data"));
        Map<String, Object> dto = Json.obj(d.get("studiedLessonDto"));
        String tokenId = Json.str(dto, "id", "0");
        String token = Base64.getEncoder().encodeToString(tokenId.getBytes(StandardCharsets.UTF_8));
        String serverTime = Json.str(dto, "studyTotalTime", "0");
        return new String[]{token, serverTime};
    }

    /** 上报一次进度。raw_ev 按 Python video.py regular 10 项构造。 */
    private void reportProgress(VideoInfo v, String recruitId, String courseId,
                                String token, int played, int delta, String uuid) throws Exception {
        String ts = java.time.Duration.ofSeconds(Math.min(v.videoSec(), played)).toString(); // 0:01:40
        List<Object> raw = new ArrayList<>();
        raw.add(recruitId);
        raw.add(v.lessonId());
        raw.add(v.entryId());      // video.id (small lesson id)
        raw.add(v.videoId());      // video.videoId
        raw.add(v.chapterId());
        raw.add("0");
        raw.add(delta);
        raw.add(played);
        raw.add(ts);
        raw.add(uuid + "zhs");     // 必须是 zhs 后缀
        String sdsew = new EvEncode("zzpttjd").encode(raw);
        WatchPoint wp = new WatchPoint();
        wp.add(played);
        String ewssw = wp.get();
        String data = "{\"ewssw\":\"" + ewssw + "\",\"sdsew\":\"" + sdsew
                + "\",\"zwsds\":\"" + token + "\",\"courseId\":" + courseId + "}";
        Map<String, Object> o = zhidaoQuery(STUDY + "/gateway/t/v1/learning/saveDatabaseIntervalTimeV2", data);
        backend.log("dim", "进度上报 " + v.videoId() + " " + played + "s → code=" + Json.num(o, "code", -999));
    }

    /** 刷单个知到视频：把 played 从 0 推到 video_sec*0.91。 */
    private void playVideo(VideoInfo v, String recruitId, String courseId, String uuid,
                           ProgressFn cb, int idx, int total) throws Exception {
        if (v.done()) { cb.accept(v.videoId(), 100, "已完成跳过"); return; }
        int end = Math.max(1, (int)(v.videoSec() * 0.91));
        String[] tok = prelearningNote(v, recruitId, courseId);
        String token = tok[0];
        int serverTime = Integer.parseInt(tok[1].isEmpty() ? "0" : tok[1]);
        WatchPoint wp = new WatchPoint();
        int played = Math.max(0, serverTime);
        int lastSubmit = played;
        int delta = 0;
        int interval = 30;
        for (int tick = 0; tick < 3600 && played < end; tick++) {
            int step = 5; // 每 5 秒推进（压缩真实时间，服务端按上报值判定）
            played = Math.min(end, played + step);
            delta += step;
            wp.add(played);
            if (delta >= interval || played >= end) {
                try {
                    String ts = java.time.Duration.ofSeconds(Math.min(v.videoSec(), played)).toString();
                    List<Object> raw = new ArrayList<>();
                    raw.add(recruitId); raw.add(v.lessonId()); raw.add(v.entryId());
                    raw.add(v.videoId()); raw.add(v.chapterId()); raw.add("0");
                    raw.add(delta); raw.add(played); raw.add(ts); raw.add(uuid + "zhs");
                    String sdsew = new EvEncode("zzpttjd").encode(raw);
                    String data = "{\"ewssw\":\"" + wp.get() + "\",\"sdsew\":\"" + sdsew
                            + "\",\"zwsds\":\"" + token + "\",\"courseId\":" + courseId + "}";
                    Http.Resp r = http.postForm(STUDY + "/gateway/t/v1/learning/saveDatabaseIntervalTimeV2",
                            encryptedForm(data, videoCipher), COMMON_HEADERS);
                    Map<String, Object> o = Json.obj(Json.parse(r.body()));
                    int code = Json.num(o, "code", -999);
                    if (code == -12) throw new IllegalStateException("CAPTCHA:需要验证码");
                    if (code == -10) {
                        // 多窗口：刷 token 重试一次
                        Thread.sleep(3000);
                        tok = prelearningNote(v, recruitId, courseId);
                        token = tok[0];
                        continue;
                    }
                    if (code == -9) throw new IllegalStateException("学习时长已达上限(-9)");
                    if (code != 0) {
                        backend.log("warn", "上报 code=" + code + "，重试");
                        continue;
                    }
                    lastSubmit = played;
                    delta = 0;
                    wp.reset();
                    wp.add(played);
                    cb.accept(v.videoId(), (int)((idx + (double)played/end) / total * 100),
                            "进度 " + played + "/" + end + "s");
                } catch (IllegalStateException e) {
                    throw e;
                } catch (Exception e) {
                    backend.log("warn", "上报异常 " + e.getMessage());
                }
            }
        }
        cb.accept(v.videoId(), (int)((idx + 1.0) / total * 100), "完成");
    }

    @Override
    public void brush(List<CourseRow> rows, ProgressFn cb) throws Exception {
        reloadCookies();
        BrushProfile prof = BrushProfile.of("zhs");
        int jobs = prof.jobs(backend.configSafe());
        double speed = prof.speed(backend.configSafe());
        backend.log("info", "智慧树刷课：并发 " + jobs + "，倍速 " + speed);
        String uuid = parseUuid();
        if (rows.isEmpty()) { cb.accept("无课程", 100, "没有选中课程"); return; }
        int ci = 0;
        for (CourseRow row : rows) {
            ci++;
            String kind = row.extra("kind");
            if ("polymas".equals(kind)) { brushPolymas(row, cb); continue; }
            String rac = row.extra("rac");
            String recruitId = row.extra("recruitId");
            String cid = row.extra("courseId");
            if (rac.isEmpty()) { cb.accept(row.name(), 100, "跳过：缺少 racId"); continue; }
            // 跨站登录（study 域种 SESSION）——刷课前置，缺了上报会 421 无权限
            try {
                String fromurl = "https://studyh5.zhihuishu.com/videoStudy.html#/studyVideo?recruitAndCourseId=" + rac;
                http.get(STUDY + "/login/gologin?fromurl=" + enc(fromurl), COMMON_HEADERS);
            } catch (Exception e) {
                backend.log("warn", "gologin 失败：" + e.getMessage());
            }
            if (recruitId.isEmpty() || recruitId.equals("0")) {
                // queryCourse 兜底拿 recruitId + courseInfo.courseId
                try {
                    Map<String, Object> qo = zhidaoQuery(STUDY + "/gateway/t/v1/learning/queryCourse",
                            "{\"recruitAndCourseId\":\"" + rac + "\"}");
                    Map<String, Object> qd = Json.obj(qo.get("data"));
                    recruitId = Json.str(qd, "recruitId");
                    Map<String, Object> ci2 = Json.obj(qd.get("courseInfo"));
                    cid = Json.str(ci2, "courseId");
                } catch (Exception e) {
                    cb.accept(row.name(), 100, "queryCourse 失败：" + e.getMessage());
                    continue;
                }
            }
            // videolist
            Map<String, Object> vo = zhidaoQuery(STUDY + "/gateway/t/v1/learning/videolist",
                    "{\"recruitAndCourseId\":\"" + rac + "\"}");
            Map<String, Object> vd = Json.obj(vo.get("data"));
            List<VideoInfo> videos = collectVideos(vd.get("videoChapterDtos"), rac);
            Map<String, Boolean> states = queryWatchState(videos, recruitId);
            List<VideoInfo> pending = new ArrayList<>();
            for (VideoInfo v : videos) if (!states.getOrDefault(v.videoId(), v.done())) pending.add(v);
            backend.log("info", row.name() + "：" + videos.size() + " 个视频，待刷 " + pending.size());
            cb.accept(row.name(), 0, "待刷 " + pending.size() + " 个视频");
            int vi = 0;
            for (VideoInfo v : pending) {
                vi++;
                try {
                    playVideo(v, recruitId.isEmpty() ? "0" : recruitId,
                            cid.isEmpty() ? "0" : cid, uuid, cb, vi, pending.size());
                } catch (IllegalStateException e) {
                    if (e.getMessage().startsWith("CAPTCHA")) {
                        backend.log("err", "需要验证码，停止刷课");
                        cb.accept(row.name(), 100, "需要验证码，已停止");
                        return;
                    }
                    backend.log("warn", v.videoId() + "：" + e.getMessage());
                } catch (Exception e) {
                    backend.log("warn", v.videoId() + "：" + e.getMessage());
                }
            }
            cb.accept(row.name(), 100, "课程完成 " + pending.size() + " 个");
        }
    }

    /** AI 智课刷课：resource_tree 展开 → 逐个 resource_detail 拿时长 → report 上报到 100。 */
    private void brushPolymas(CourseRow row, ProgressFn cb) throws Exception {
        String cid = row.extra("courseId");
        int term = Integer.parseInt(row.extra("term").isEmpty() ? "0" : row.extra("term"));
        if (term == 0) term = polymasTermOf(cid);
        String classId = row.extra("classId").isEmpty() ? polymasClassOf(cid, term) : row.extra("classId");
        String folder = polymasFolder(cid, term);
        if (folder.isEmpty()) { cb.accept(row.name(), 100, "没有学习资源库"); return; }

        Map<String, Object> tree = polymasPost("/student-course/study/student/resource/queryTree",
                "{\"libraryFolderId\":\"" + folder + "\",\"classId\":\"" + classId
                        + "\",\"courseId\":\"" + cid + "\",\"term\":" + term + "}");
        List<Map<String, Object>> leaves = new ArrayList<>();
        polymasWalk(tree.get("data"), leaves);
        List<Map<String, Object>> pending = new ArrayList<>();
        for (var n : leaves) {
            double rate = Json.num(n, "completePercentage", 0);
            if (!Boolean.TRUE.equals(n.get("isFinished")) && rate < 100.0) pending.add(n);
        }
        cb.accept(row.name(), 0, "待刷 " + pending.size() + " 个资源");
        backend.log("info", row.name() + "：AI 智课 " + leaves.size() + " 个资源，待刷 " + pending.size());

        int idx = 0, done = 0;
        for (Map<String, Object> n : pending) {
            idx++;
            String rid = Json.str(n, "id");
            try {
                Map<String, Object> det = Json.obj(polymasDetail(cid, folder, rid, term).get("data"));
                int total = Json.num(det, "duration", 0);
                int end = Json.num(det, "endWatchTime", 0);
                if (total <= 0) total = 600;   // 无时长兜底
                double rate = Json.num(det, "completePercentage", 0);
                int start = end > 0 ? end : 0;
                // 每 30 秒一个窗口上报到 total
                for (int t = start; t < total; t += 30) {
                    int wEnd = Math.min(total, t + 30);
                    polymasReport(cid, rid, t, wEnd);
                    Thread.sleep(200);
                }
                done++;
                cb.accept(row.name(), (int) (idx * 100.0 / Math.max(1, pending.size())),
                        rid + " 完成 " + (done) + "/" + pending.size());
            } catch (Exception e) {
                backend.log("warn", rid + "：" + e.getMessage());
            }
        }
        cb.accept(row.name(), 100, "AI 智课刷完 " + done + "/" + pending.size());
    }
}
