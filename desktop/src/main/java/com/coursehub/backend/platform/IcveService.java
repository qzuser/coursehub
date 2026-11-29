package com.coursehub.backend.platform;

import com.coursehub.backend.core.*;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 智慧职教服务（Java 实现）。走 MoocClient 链路：sso_token → 门户换票 → 列课程。
 * 协议来自 icve/mooc.py。
 */
public final class IcveService implements PlatformService {
    private static final String PORTAL = "https://www.icve.com.cn/prod-api";
    private static final String AI = "https://ai.icve.com.cn/prod-api";

    private final Backend backend;
    private final Http http = new Http();
    private String ssoToken = "";
    private String portalToken = "";
    private String aiToken = "";

    public IcveService(Backend backend) {
        this.backend = backend;
        loadAuth();
    }

    /** 读 sso_token（config.ini [auth] 优先，其次 state/session.json）。 */
    private void loadAuth() {
        try {
            Config cfg = backend.config();
            ssoToken = cfg.get("auth", "sso_token", "").trim();
            if (ssoToken.isEmpty()) {
                Path sess = backend.profiles().current().stateDir().resolve("session.json");
                if (Files.exists(sess)) {
                    Map<String, Object> o = Json.obj(Json.parse(Profiles.read(sess)));
                    ssoToken = Json.str(o, "sso_token");
                }
            }
        } catch (Exception e) {
            backend.log("warn", "智慧职教登录态读取失败：" + e.getMessage());
        }
    }

    @Override public String key() { return "icve"; }
    @Override public String label() { return "智慧职教"; }

    @Override
    public boolean loggedIn() {
        try { return backend.profiles().loginStatus().icve(); }
        catch (Exception e) { return false; }
    }

    /** 门户换票 + AI 域换票。 */
    private void login() throws Exception {
        if (ssoToken.isEmpty()) throw new IllegalStateException("智慧职教还没登录");
        // 门户票
        Http.Resp p = http.postForm(PORTAL + "/uc/passLogin?token=" + enc(ssoToken), "",
                Map.of("isToken", "false", "Referer", "https://www.icve.com.cn/userCenter"));
        Map<String, Object> po = Json.obj(Json.parse(p.body()));
        if (Json.num(po, "code", -1) != 200) {
            throw new IllegalStateException("门户换票失败：" + Json.str(po, "msg"));
        }
        portalToken = Json.str(po, "data");
        http.setCookie("token", ssoToken);
        http.setCookie("zhzj-Token", portalToken);
        // AI 票
        try {
            Http.Resp a = http.get(AI + "/auth/passLogin?token=" + enc(ssoToken),
                    Map.of("Referer", "https://ai.icve.com.cn/"));
            Map<String, Object> ao = Json.obj(Json.parse(a.body()));
            Map<String, Object> d = Json.obj(ao.get("data"));
            aiToken = Json.str(d, "access_token");
            if (aiToken.isEmpty()) aiToken = Json.str(d, "accessToken");
        } catch (Exception e) {
            backend.log("warn", "AI 域换票失败：" + e.getMessage());
        }
    }

    private Map<String, String> portalHeaders() {
        Map<String, String> h = new LinkedHashMap<>();
        h.put("Authorization", "Bearer " + portalToken);
        h.put("Referer", "https://www.icve.com.cn/");
        return h;
    }

    @Override
    public List<CourseRow> courses(boolean deep) throws Exception {
        login();
        List<CourseRow> rows = new ArrayList<>();
        Map<String, String> seen = new LinkedHashMap<>();
        // myCourse + myLearn 两个接口去重
        for (String endpoint : new String[]{"myCourse", "myLearn"}) {
            String url = PORTAL + "/mooc/" + endpoint + "?pageNum=1&pageSize=100";
            Http.Resp r = http.get(url, portalHeaders());
            for (Object item : rowsOf(Json.parse(r.body()))) {
                Map<String, Object> c = Json.obj(item);
                String cid = Json.str(c, "courseId");
                if (cid.isEmpty()) cid = Json.str(c, "id");
                String infoId = Json.str(c, "courseInfoId");
                String name = Json.str(c, "courseName");
                if (name.isEmpty()) name = Json.str(c, "openCourseName");
                if (name.isEmpty()) name = Json.str(c, "courseInfoName");
                if (cid.isEmpty() || seen.containsKey(cid)) continue;
                seen.put(cid, infoId);
                int total = 0, done = 0;
                String status = "待统计";
                if (deep) {
                    try {
                        int[] stat = cellStat(cid, infoId);
                        total = stat[0]; done = stat[1];
                        status = (total > 0 && done >= total) ? "已完成"
                                : (total > 0 ? "待刷 " + (total - done) : "");
                    } catch (Exception e) {
                        status = "统计失败：" + e.getClass().getSimpleName();
                    }
                }
                Map<String, String> extra = new LinkedHashMap<>();
                extra.put("infoId", infoId);
                rows.add(new CourseRow("icve", cid, name, total, done, status, extra));
            }
        }
        return rows;
    }

    private int[] cellStat(String courseId, String infoId) throws Exception {
        String base = AI + "/course/studyRecord/";
        Http.Resp doneR = http.get(base + "completed/courseware?courseInfoId=" + enc(infoId)
                + "&courseId=" + enc(courseId), aiHeaders());
        Map<String, Object> doneSet = new LinkedHashMap<>();
        for (Object id : rowsOf(Json.parse(doneR.body()))) doneSet.put(Json.str(id), "1");
        Http.Resp cellR = http.get(base + "getCellStudyList?courseInfoId=" + enc(infoId)
                + "&courseId=" + enc(courseId) + "&pageNum=1&pageSize=500", aiHeaders());
        List<Object> cells = rowsOf(Json.parse(cellR.body()));
        int total = cells.size(), done = 0;
        for (Object item : cells) {
            Map<String, Object> c = Json.obj(item);
            String sid = Json.str(c, "sourceId");
            if (sid.isEmpty()) sid = Json.str(c, "nodeId");
            if (doneSet.containsKey(sid)) done++;
        }
        return new int[]{total, done};
    }

    private Map<String, String> aiHeaders() {
        Map<String, String> h = new LinkedHashMap<>();
        h.put("Authorization", "Bearer " + aiToken);
        h.put("X-AI-Token", "Bearer " + aiToken);
        h.put("Referer", "https://ai.icve.com.cn/app/");
        return h;
    }

    /** 通用行提取：list 直接返回；dict 找 rows/data/list/records。 */
    private List<Object> rowsOf(Object root) {
        if (root instanceof List<?> l) return new ArrayList<>(l);
        Map<String, Object> o = Json.obj(root);
        for (String k : new String[]{"rows", "data", "list", "records"}) {
            Object v = o.get(k);
            if (v instanceof List<?>) return new ArrayList<>((List<Object>) v);
            if (v instanceof Map<?, ?>) {
                Map<String, Object> inner = Json.obj(v);
                for (String k2 : new String[]{"rows", "list", "records"}) {
                    if (inner.get(k2) instanceof List<?>)
                        return new ArrayList<>((List<Object>) inner.get(k2));
                }
            }
        }
        return List.of();
    }

    /** 登录态探测：尝试换票列课程，返回 VALID/EXPIRED/NONE。 */
    public Profiles.LoginState verifyLogin() {
        if (ssoToken.isEmpty() && backend.configSafe() != null && backend.configSafe().get("auth", "token", "").isEmpty()) {
            return Profiles.LoginState.NONE;
        }
        try {
            login();
            http.get(PORTAL + "/mooc/myCourse?pageNum=1&pageSize=1", portalHeaders());
            return Profiles.LoginState.VALID;
        } catch (Exception e) {
            return Profiles.LoginState.EXPIRED;
        }
    }

    /** 课件任务（刷课用）。 */
    private record Cell(String sourceId, String courseId, String infoId, double total, boolean done, boolean image) {}

    /** 列出某门课所有课件 + 已完成集合。 */
    private List<Cell> collectCells(String courseId, String infoId) throws Exception {
        String base = AI + "/course/studyRecord/";
        Http.Resp doneR = http.get(base + "completed/courseware?courseInfoId=" + enc(infoId)
                + "&courseId=" + enc(courseId), aiHeaders());
        java.util.Set<String> doneSet = new java.util.HashSet<>();
        for (Object id : rowsOf(Json.parse(doneR.body()))) doneSet.add(Json.str(id));

        Http.Resp cellR = http.get(base + "getCellStudyList?courseInfoId=" + enc(infoId)
                + "&courseId=" + enc(courseId) + "&pageNum=1&pageSize=500", aiHeaders());
        List<Cell> out = new ArrayList<>();
        for (Object item : rowsOf(Json.parse(cellR.body()))) {
            Map<String, Object> c = Json.obj(item);
            String sid = Json.str(c, "sourceId");
            if (sid.isEmpty()) sid = Json.str(c, "nodeId");
            if (sid.isEmpty()) continue;
            double sec = Json.num(c, "videoTime", 0);
            boolean isImage = Json.str(c, "fileType").equalsIgnoreCase("image")
                    || Json.str(c, "file_type").equalsIgnoreCase("image");
            if (sec <= 0) sec = 600;   // 无时长兜底 10 分钟
            out.add(new Cell(sid, courseId, infoId, sec, doneSet.contains(sid), isImage));
        }
        return out;
    }

    /** 上报一次学习记录（明文 JSON，aiHeaders）。 */
    private boolean beat(Cell cell, double pos) throws Exception {
        Map<String, Object> rec = new LinkedHashMap<>();
        rec.put("actualNum", pos);
        rec.put("lastNum", pos);
        rec.put("resourceTotalNum", cell.total());
        rec.put("totalNum", cell.total());
        rec.put("studyDuration", cell.total());
        rec.put("speed", 100.0);
        rec.put("courseId", cell.courseId());
        rec.put("courseInfoId", cell.infoId());
        rec.put("sourceId", cell.sourceId());
        rec.put("id", java.util.UUID.randomUUID().toString().toUpperCase());
        Http.Resp r = http.postJson(AI + "/course/studyRecord", Json.stringify(rec), aiHeaders());
        int code = Json.num(Json.obj(Json.parse(r.body())), "code", -1);
        if (code != 200) backend.log("warn", "职教上报 sourceId=" + cell.sourceId() + " code=" + code);
        return code == 200;
    }

    @Override
    public void brush(List<CourseRow> rows, ProgressFn cb) throws Exception {
        login();
        BrushProfile prof = BrushProfile.of("icve");
        int jobs = prof.jobs(backend.configSafe());
        backend.log("info", "职教刷课：并发 " + jobs + "，倍速固定 1.0");
        int totalCells = 0, doneCells = 0;
        for (CourseRow row : rows) {
            List<Cell> cells = collectCells(row.key(), row.extra("infoId").isEmpty() ? row.key() : row.extra("infoId"));
            List<Cell> pending = new ArrayList<>();
            for (Cell c : cells) if (!c.done()) pending.add(c);
            cb.accept(row.name(), 0, "待刷 " + pending.size() + " 个课件");
            int ci = 0;
            for (Cell c : pending) {
                ci++;
                totalCells++;
                try {
                    int n = c.image() ? 1 : (int) Math.ceil(c.total() / 5.0);
                    for (int i = 1; i <= n; i++) {
                        double pos = (i == n) ? c.total() : Math.min(c.total(), i * 5.0);
                        boolean ok = beat(c, pos);
                        if (!ok) { Thread.sleep(1500); beat(c, pos); }  // 失败重试一次
                        if (i % 2 == 0 || i == n) Thread.sleep(120);
                    }
                    doneCells++;
                    cb.accept(row.name(), (int) (ci * 100.0 / Math.max(1, pending.size())),
                            "课件 " + ci + "/" + pending.size());
                } catch (Exception e) {
                    backend.log("warn", "课件 " + c.sourceId() + " 失败：" + e.getMessage());
                }
            }
        }
        cb.accept("完成", 100, "职教刷课结束 " + doneCells + "/" + totalCells);
    }

    private static String enc(String s) {
        return java.net.URLEncoder.encode(s, java.nio.charset.StandardCharsets.UTF_8);
    }
}
