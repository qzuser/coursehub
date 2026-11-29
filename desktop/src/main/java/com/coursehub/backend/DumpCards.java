package com.coursehub.backend;

import com.coursehub.backend.core.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

/** 诊断：dump 学习通某章节 knowledge/cards HTML（含 mArg 任务点类型）。 */
public class DumpCards {
    public static void main(String[] args) throws Exception {
        Path root = Path.of(args.length > 0 ? args[0] : System.getProperty("user.dir"));
        Http http = new Http();
        String ck = Profiles.read(root.resolve("profiles/default/state/chaoxing_cookies.txt")).trim();
        for (String part : ck.split(";")) {
            String[] kv = part.trim().split("=", 2);
            if (kv.length == 2) http.setCookie(kv[0].trim(), kv[1].trim());
        }
        // 从 point-dump.html 里找第一个 knowledgeJobCount 章节的 knowledgeid
        String pointHtml = Profiles.read(root.resolve("desktop/point-dump.html"));
        String enc = "", cpi = "", courseId = "", clazzId = "";
        for (String line : pointHtml.split("\\R")) {
            if (line.contains("id=\"cpi\"")) cpi = attr(line, "value");
            if (line.contains("id=\"courseId\"")) courseId = attr(line, "value");
            if (line.contains("id=\"clazzId\"")) clazzId = attr(line, "value");
            if (line.contains("id=\"enc\"")) enc = attr(line, "value");
        }
        // 找第一个 knowledgeJobCount 那行的前面 checkbox value
        String knowId = "";
        String[] lines = pointHtml.split("\\R");
        for (int i = 0; i < lines.length; i++) {
            if (lines[i].contains("knowledgeJobCount")) {
                for (int j = i; j >= Math.max(0, i - 12); j--) {
                    if (lines[j].contains("checkbox") && lines[j].contains("value=\"")) {
                        knowId = attr(lines[j], "value");
                        if (!knowId.isEmpty()) break;
                    }
                }
                break;
            }
        }
        System.out.println("courseId=" + courseId + " clazzId=" + clazzId + " cpi=" + cpi + " knowledgeid=" + knowId);
        String url = "https://mooc1.chaoxing.com/mooc-ans/knowledge/cards?clazzid=" + clazzId
                + "&courseid=" + courseId + "&knowledgeid=" + knowId + "&ut=s&cpi=" + cpi
                + "&v=2025-0424-1038-3&mooc2=1&num=0";
        Http.Resp r = http.get(url);
        Files.writeString(root.resolve("desktop/cards-dump.html"), r.body(), StandardCharsets.UTF_8);
        System.out.println("DUMPED cards[" + r.status() + "] " + r.body().length() + " chars");
        int idx = r.body().indexOf("mArg=");
        System.out.println("mArg at " + idx + ": " + (idx >= 0 ? r.body().substring(idx, Math.min(idx + 500, r.body().length())) : "NONE"));
    }

    static String attr(String line, String key) {
        int i = line.indexOf(key + "=\"");
        if (i < 0) return "";
        i += key.length() + 2;
        int e = line.indexOf('"', i);
        return e > i ? line.substring(i, e) : "";
    }
}
