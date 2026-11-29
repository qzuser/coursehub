package com.coursehub.backend.core;

import java.net.*;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

/**
 * enncy 题库查询（coursehub 实际用的实现）。
 * GET https://tk.enncy.cn/query?title=&token=&type=
 * 返回 {"code":1,"data":{"answer":...,"ai":...}}；code=0=无答案。
 */
public final class BankClient {
    private final String token;
    private final HttpClient client = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10)).build();
    private static final String URL = "https://tk.enncy.cn/query";
    private static final String UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36";

    /** 题库缓存：题干 hash → 答案（持久化到 state/question-bank.json，重启不丢）。 */
    private final Map<String, String> cache = new ConcurrentHashMap<>();
    private final java.nio.file.Path cacheFile;
    /** 共享缓存：两端共用一份，web 查到的桌面端直接能用。 */
    private final java.nio.file.Path sharedCacheFile;

    /** 共享缓存路径：系统属性 coursehub.root > 环境变量 CH_SHARED_CACHE > 当前目录。 */
    private static java.nio.file.Path sharedPath() {
        String root = System.getProperty("coursehub.root");
        if (root != null && !root.isBlank()) return java.nio.file.Path.of(root, "shared", "question-bank.json");
        String env = System.getenv("CH_SHARED_CACHE");
        if (env != null && !env.isBlank()) return java.nio.file.Path.of(env, "question-bank.json");
        return java.nio.file.Path.of("shared", "question-bank.json");
    }

    public BankClient(String token) {
        this(token, null);
    }

    public BankClient(String token, java.nio.file.Path stateDir) {
        this.token = token;
        this.cacheFile = stateDir == null ? null : stateDir.resolve("question-bank.json");
        this.sharedCacheFile = sharedPath();
        load();
    }

    private void load() {
        // 1) 本地 state 缓存
        if (cacheFile != null && java.nio.file.Files.exists(cacheFile)) {
            merge(cacheFile);
        }
        // 2) 共享缓存（另一端查到的）
        merge(sharedCacheFile);
    }

    private void merge(java.nio.file.Path f) {
        if (f == null || !java.nio.file.Files.exists(f)) return;
        try {
            Object root = Json.parse(java.nio.file.Files.readString(f, StandardCharsets.UTF_8));
            for (var e : Json.obj(root).entrySet()) {
                cache.putIfAbsent(e.getKey(), String.valueOf(e.getValue()));
            }
        } catch (Exception ignored) {}
    }

    private void save() {
        // 写本地
        if (cacheFile != null) {
            try {
                java.nio.file.Files.createDirectories(cacheFile.getParent());
                java.nio.file.Files.writeString(cacheFile, Json.stringify(cache), StandardCharsets.UTF_8);
            } catch (Exception ignored) {}
        }
        // 写共享
        try {
            java.nio.file.Files.createDirectories(sharedCacheFile.getParent());
            java.nio.file.Files.writeString(sharedCacheFile, Json.stringify(cache), StandardCharsets.UTF_8);
        } catch (Exception ignored) {}
    }

    /** 查题库，返回原始答案文本；无答案返回空串。 */
    public String query(String title, int qtype) {
        if (title == null || title.isBlank()) return "";
        String key = qtype + "|" + title;
        if (cache.containsKey(key)) return cache.get(key);
        try {
            String url = URL + "?title=" + URLEncoder.encode(title.substring(0, Math.min(400, title.length())), StandardCharsets.UTF_8)
                    + "&token=" + URLEncoder.encode(token == null ? "" : token, StandardCharsets.UTF_8)
                    + "&type=" + typeStr(qtype);
            HttpRequest req = HttpRequest.newBuilder(URI.create(url))
                    .timeout(Duration.ofSeconds(20)).header("User-Agent", UA).GET().build();
            HttpResponse<String> r = client.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            Map<String, Object> o = Json.obj(Json.parse(r.body()));
            int code = Json.num(o, "code", 0);
            if (code == 1) {
                Map<String, Object> d = Json.obj(o.get("data"));
                String ans = Json.str(d, "answer");
                if (ans.isEmpty()) ans = Json.str(d, "ai");
                if (!ans.isEmpty()) { cache.put(key, ans); save(); return ans; }
            }
        } catch (Exception ignored) {}
        cache.put(key, "");   // 记录无答案，避免重复扣次数
        save();
        return "";
    }

    private static String typeStr(int qtype) {
        return switch (qtype) {
            case 1 -> "single"; case 2 -> "multiple"; case 3 -> "completion";
            case 14 -> "judgement"; default -> "unknown";
        };
    }

    /**
     * 把题库答案映射到选项 ID。
     * optionIds = 选项ID列表，optionTexts = 对应文本。
     * 单选/判断返回 "12345"，多选返回 "1,2,3"，填空返回原文。
     */
    public static String toAnswer(String rawAnswer, int qtype,
                                  List<String> optionIds, List<String> optionTexts) {
        if (rawAnswer == null || rawAnswer.isBlank()) return "";
        if (qtype == 3) return rawAnswer.trim();  // 填空：原文（/分隔）
        // 按分隔符切
        String[] parts = rawAnswer.split("[#\\n\\r;；,，、|]+");
        List<String> selected = new ArrayList<>();
        for (String part : parts) {
            String p = part.trim();
            if (p.isEmpty()) continue;
            // 1) 直接是选项 ID
            for (int i = 0; i < optionIds.size(); i++) {
                if (p.equalsIgnoreCase(optionIds.get(i))) { selected.add(optionIds.get(i)); break; }
            }
            if (!selected.isEmpty() && selected.get(selected.size() - 1).equalsIgnoreCase(p)) continue;
            // 2) 字母 A/B/C/D → 序号
            if (p.length() == 1 && p.charAt(0) >= 'A' && p.charAt(0) <= 'Z') {
                int idx = p.charAt(0) - 'A';
                if (idx < optionIds.size()) { selected.add(optionIds.get(idx)); continue; }
            }
            // 3) 文本精确/包含匹配
            for (int i = 0; i < optionTexts.size(); i++) {
                String t = norm(optionTexts.get(i));
                if (!t.isEmpty() && (t.equals(norm(p)) || t.contains(norm(p)) || norm(p).contains(t))) {
                    selected.add(optionIds.get(i)); break;
                }
            }
        }
        if (selected.isEmpty()) return "";
        // 去重
        LinkedHashSet<String> uniq = new LinkedHashSet<>(selected);
        return String.join(",", uniq);
    }

    private static String norm(String s) {
        return s == null ? "" : s.replaceAll("<[^>]+>", "")
                .replaceAll("\\s+", "").replaceAll("[。.，,；;：:]", "").toLowerCase();
    }
}
