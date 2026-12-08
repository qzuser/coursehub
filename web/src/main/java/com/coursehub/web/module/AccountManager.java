package com.coursehub.web.module;

import com.coursehub.backend.core.Backend;
import com.coursehub.backend.core.Profiles;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 多账号管理：每个档案一个独立 Backend 实例，互不干扰，可并发刷课。
 * 底层档案数据复用 Backend.profiles（profiles/<slug>/）。
 */
public final class AccountManager {
    private final Path root;
    private final Map<String, Backend> backends = new ConcurrentHashMap<>();
    private final java.util.function.BiConsumer<String, String> logSink;

    public AccountManager(Path root) { this(root, null); }
    public AccountManager(Path root, java.util.function.BiConsumer<String, String> logSink) {
        this.root = root;
        this.logSink = logSink != null ? logSink : (lvl, msg) -> {};
    }

    public Backend backend(String slug) {
        // 每个 Backend 固定到自己的档案，避免服务层读全局 current.txt 串号。
        if (!Profiles.isValidSlug(slug)) slug = "default";
        String key = slug;
        return backends.computeIfAbsent(key, k -> new Backend(root, logSink, k));
    }

    public Backend current(java.util.function.Consumer<String> logSink) {
        String slug;
        try { slug = new Backend(root, null).currentProfile(); }
        catch (Exception e) { slug = "default"; }
        return backend(slug);
    }

    /** 列出所有账号 + 登录态。 */
    public List<Map<String, Object>> list() {
        List<Map<String, Object>> out = new ArrayList<>();
        try {
            Backend b = new Backend(root, null);
            String current = b.currentProfile();
            for (String[] p : b.listProfiles()) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("slug", p[0]); m.put("name", p[1]);
                m.put("created", p[2]); m.put("current", p[0].equals(current));
                try {
                    var st = backend(p[0]).loginStatus();
                    m.put("zhs", st.zhs()); m.put("icve", st.icve()); m.put("chaoxing", st.chaoxing());
                } catch (Exception e) {
                    m.put("zhs", false); m.put("icve", false); m.put("chaoxing", false);
                }
                out.add(m);
            }
        } catch (Exception ignored) {}
        return out;
    }

    public boolean switchTo(String slug) {
        try { new Backend(root, null).switchProfile(slug); return true; }
        catch (Exception e) { return false; }
    }

    public String create(String name) {
        try { return new Backend(root, null).createProfile(name).slug(); }
        catch (Exception e) { return ""; }
    }

    /** 删除账号（连带登录态和配置）。当前档案/最后一个不可删。 */
    public boolean delete(String slug) {
        try {
            if (!Profiles.isValidSlug(slug)) return false;
            var b = new Backend(root, null);
            String current = b.currentProfile();
            if (slug.equals(current)) return false;
            if (b.listProfiles().size() <= 1) return false;
            Path base = b.profiles().profilesDir().normalize();
            Path dir = base.resolve(slug).normalize();
            // 双保险：slug 合法 + 解析结果必须仍在 profilesDir 下，杜绝越界删除。
            if (!dir.startsWith(base) || !java.nio.file.Files.isDirectory(dir)) return false;
            try (var st = java.nio.file.Files.walk(dir)) {
                st.sorted(Comparator.reverseOrder()).forEach(p -> {
                    try { java.nio.file.Files.deleteIfExists(p); } catch (Exception ignored) {}
                });
            }
            backends.remove(slug);
            return true;
        } catch (Exception e) { return false; }
    }

    public void invalidate(String slug) { backends.remove(slug); }
}
