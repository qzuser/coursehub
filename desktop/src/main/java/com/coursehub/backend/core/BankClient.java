package com.coursehub.backend.core;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicReference;

/**
 * enncy 题库查询（coursehub 实际用的实现）。
 * GET https://tk.enncy.cn/query?title=&token=&type=
 * 返回 {"code":1,"data":{"answer":...,"ai":...}}；code=0=无答案。
 */
public final class BankClient {
    private final String token;
    private final boolean enabled;
    private final HttpClient client = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10)).build();
    private static final String URL = "https://tk.enncy.cn/query";
    private static final String UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36";

    /** 题库缓存：题干 hash → 答案（持久化到 state/question-bank.json，重启不丢）。 */
    private final Map<String, String> cache = new ConcurrentHashMap<>();
    private final Path cacheFile;
    /** 共享缓存：两端共用一份，web 查到的桌面端直接能用。 */
    private final Path sharedCacheFile;

    /** 共享缓存写锁：多个 BankClient / 多个进程间不能丢对方的条目。 */
    private static final Object SHARED_LOCK = new Object();

    /** 同一 key 的并发查询合并为一次网络请求；不同 key / 不同档案互不阻塞。 */
    private final Map<String, InFlight> inFlight = new ConcurrentHashMap<>();

    /** 仅用于测试的查询注入点；生产始终为 null（走 fetchAnswer 的真实 HTTP）。 */
    private final java.util.function.BiFunction<String, Integer, String> queryFn;

    private static final class InFlight {
        final CountDownLatch done = new CountDownLatch(1);
        final AtomicReference<String> answer = new AtomicReference<>("");
    }

    /** 共享缓存路径：默认取档案根目录下的 shared/；CH_SHARED_CACHE 可覆盖。 */
    private static Path sharedPath(Path stateDir) {
        String env = System.getenv("CH_SHARED_CACHE");
        if (env != null && !env.isBlank()) return Path.of(env);
        Path root = (stateDir == null) ? Path.of(".").toAbsolutePath().normalize()
                : stateDir.toAbsolutePath().normalize();
        // stateDir = <root>/profiles/<slug>/state
        if (root.getFileName() != null && root.getFileName().toString().equals("state")) root = root.getParent();
        if (root.getFileName() != null && Profiles.isValidSlug(root.getFileName().toString())) root = root.getParent();
        if (root.getFileName() != null && root.getFileName().toString().equals("profiles")) root = root.getParent();
        return root.resolve("shared").resolve("question-bank.json");
    }

    public BankClient(String token) {
        this(token, null, true);
    }

    public BankClient(String token, Path stateDir) {
        this(token, stateDir, true);
    }

    public BankClient(String token, Path stateDir, boolean enabled) {
        this(token, stateDir, enabled, null);
    }

    /** 包内测试构造：注入查询函数以验证 singleflight / 缓存，不发真实网络请求。 */
    BankClient(String token, Path stateDir, boolean enabled,
               java.util.function.BiFunction<String, Integer, String> queryFn) {
        this.token = token;
        this.enabled = enabled;
        this.queryFn = queryFn;
        this.cacheFile = stateDir == null ? null : stateDir.resolve("question-bank.json");
        this.sharedCacheFile = sharedPath(stateDir);
        load();
    }

    private void load() {
        // 1) 本地 state 缓存
        if (cacheFile != null && Files.exists(cacheFile)) {
            mergeInto(cacheFile, cache);
        }
        // 2) 共享缓存（另一端查到的）
        mergeInto(sharedCacheFile, cache);
    }

    private static void mergeInto(Path f, Map<String, String> target) {
        if (f == null || !Files.exists(f)) return;
        try {
            Object root = Json.parse(Files.readString(f, StandardCharsets.UTF_8));
            for (var e : Json.obj(root).entrySet()) {
                String v = String.valueOf(e.getValue());
                if (!v.isEmpty()) target.putIfAbsent(e.getKey(), v);
            }
        } catch (Exception ignored) {}
    }

    private void saveLocal() {
        if (cacheFile == null) return;
        try {
            Files.createDirectories(cacheFile.getParent());
            Path tmp = Files.createTempFile(cacheFile.getParent(), ".question-bank-", ".tmp");
            try {
                Files.writeString(tmp, Json.stringify(cache), StandardCharsets.UTF_8);
                moveAtomic(tmp, cacheFile);
            } finally {
                Files.deleteIfExists(tmp);
            }
        } catch (Exception ignored) {}
    }

    private void saveShared() {
        synchronized (SHARED_LOCK) {
            try {
                Files.createDirectories(sharedCacheFile.getParent());
                Map<String, String> merged = new LinkedHashMap<>();
                mergeInto(sharedCacheFile, merged);
                merged.putAll(cache);
                Path tmp = Files.createTempFile(sharedCacheFile.getParent(), ".question-bank-", ".tmp");
                try {
                    Files.writeString(tmp, Json.stringify(merged), StandardCharsets.UTF_8);
                    moveAtomic(tmp, sharedCacheFile);
                } finally {
                    Files.deleteIfExists(tmp);
                }
            } catch (Exception ignored) {}
        }
    }

    private static void moveAtomic(Path tmp, Path target) throws java.io.IOException {
        try {
            Files.move(tmp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    /** 查题库，返回原始答案文本；无答案返回空串。 */
    public String query(String title, int qtype) {
        if (title == null || title.isBlank()) return "";
        if (!enabled) return "";
        String key = qtype + "|" + title;
        String cached = cache.get(key);
        if (cached != null) return cached;
        InFlight mine = new InFlight();
        InFlight leader = inFlight.putIfAbsent(key, mine);
        if (leader != null) {
            try {
                leader.done.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return "";
            }
            return leader.answer.get();
        }
        try {
            String ans = fetchAnswer(title, qtype);
            mine.answer.set(ans);
            return ans;
        } finally {
            inFlight.remove(key, mine);
            mine.done.countDown();
        }
    }

    /** 真正发起一次网络查询并更新缓存；HTTP 参数/载荷与原来完全一致。 */
    private String fetchAnswer(String title, int qtype) {
        String key = qtype + "|" + title;
        if (queryFn != null) {
            try {
                String ans = queryFn.apply(title, qtype);
                if (ans == null) ans = "";
                if (!ans.isEmpty()) {
                    cache.put(key, ans);
                    saveLocal();
                    saveShared();
                } else {
                    cache.put(key, "");
                }
                return ans;
            } catch (Exception e) {
                return "";
            }
        }
        try {
            String url = URL + "?title=" + URLEncoder.encode(title.substring(0, Math.min(400, title.length())), StandardCharsets.UTF_8)
                    + "&token=" + URLEncoder.encode(token == null ? "" : token, StandardCharsets.UTF_8)
                    + "&type=" + typeStr(qtype);
            HttpRequest req = HttpRequest.newBuilder(URI.create(url))
                    .timeout(Duration.ofSeconds(20)).header("User-Agent", UA).GET().build();
            HttpResponse<String> r = client.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            Map<String, Object> o = Json.obj(Json.parse(r.body()));
            int code = Json.num(o, "code", -1);
            String ans = "";
            if (code == 1) {
                Map<String, Object> d = Json.obj(o.get("data"));
                ans = Json.str(d, "answer");
                if (ans.isEmpty()) ans = Json.str(d, "ai");
            }
            if (!ans.isEmpty()) {
                cache.put(key, ans);
                saveLocal();
                saveShared();
                return ans;
            }
            // 明确的"无答案"响应（code=0 / code=1 但答案空）才缓存，避免重复扣次数。
            // 超时 / DNS / 格式错误等异常不缓存，下次可以重试。
            cache.put(key, "");
            return "";
        } catch (Exception e) {
            return "";
        }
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
