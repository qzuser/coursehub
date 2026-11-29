package com.coursehub.backend;

import com.coursehub.backend.core.*;
import com.coursehub.backend.platform.ChaoxingService;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/** 诊断：dump 学习通某门课的 studentcourse HTML，用于区分视频点/作业点。 */
public class DumpPoint {
    public static void main(String[] args) throws Exception {
        Path root = Path.of(args.length > 0 ? args[0] : System.getProperty("user.dir"));
        Backend backend = new Backend(root, (l, m) -> {});
        ChaoxingService svc = new ChaoxingService(backend);
        var rows = svc.courses(false);
        // 找一门未完成且有章节的课
        CourseRow target = null;
        for (var r : rows) {
            if (r.name().contains("大学生职业生涯规划")) { target = r; break; }
        }
        if (target == null && !rows.isEmpty()) target = rows.get(0);
        System.out.println("TARGET=" + (target == null ? "none" : target.name() + " key=" + target.key()));
        if (target == null) return;
        // 直接从 cookies 构造请求（复用 svc 的 http？它是私有的，这里用新 Http）
        Http http = new Http();
        String ck = Profiles.read(root.resolve("profiles/default/state/chaoxing_cookies.txt")).trim();
        for (String part : ck.split(";")) {
            String[] kv = part.trim().split("=", 2);
            if (kv.length == 2) http.setCookie(kv[0].trim(), kv[1].trim());
        }
        // 需要 courseId/clazzId/cpi：从列表 HTML 再解析一次（简单起见用 key=courseId，clazz/cpi 从 list 抓）
        // 这里仅 dump 第一节有代表性的：从 scanHomework 已知能取到，复用一个公开 URL 构造
        String body = "courseType=1&courseFolderId=0&query=&superstarClass=0";
        Http.Resp lr = http.postForm(
                "https://mooc2-ans.chaoxing.com/mooc2-ans/visit/courselistdata", body,
                java.util.Map.of("Referer", "https://mooc2-ans.chaoxing.com/mooc2-ans/visit/interaction?moocDomain=https://mooc1-1.chaoxing.com/mooc-ans"));
        org.jsoup.nodes.Document doc = org.jsoup.Jsoup.parse(lr.body());
        String courseId = "", clazzId = "", cpi = "";
        for (org.jsoup.nodes.Element div : doc.select("div.course")) {
            org.jsoup.nodes.Element ci = div.selectFirst("input.courseId");
            if (ci == null || !target.key().equals(ci.attr("value"))) continue;
            courseId = ci.attr("value");
            org.jsoup.nodes.Element cl = div.selectFirst("input.clazzId");
            clazzId = cl == null ? "" : cl.attr("value");
            org.jsoup.nodes.Element a = div.selectFirst("a[href]");
            java.util.regex.Matcher m = a == null ? null : java.util.regex.Pattern.compile("cpi=(.*?)&").matcher(a.attr("href"));
            cpi = (m != null && m.find()) ? m.group(1) : "";
            break;
        }
        System.out.println("courseId=" + courseId + " clazzId=" + clazzId + " cpi=" + cpi);
        String url = "https://mooc2-ans.chaoxing.com/mooc2-ans/mycourse/studentcourse?courseid="
                + courseId + "&clazzid=" + clazzId + "&cpi=" + cpi + "&ut=s";
        Http.Resp pr = http.get(url);
        Files.writeString(root.resolve("desktop/point-dump.html"), pr.body(), StandardCharsets.UTF_8);
        System.out.println("DUMPED " + pr.body().length() + " chars -> desktop/point-dump.html");
    }
}
