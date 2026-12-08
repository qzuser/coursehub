package com.coursehub.backend.core;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 多账号档案（对应 Python app/backend/profiles.py）。
 * 配置 / 登录态 / 日志都跟着"当前档案"走。根路径 = exe 所在目录（便携版）。
 */
public final class Profiles {
    private final Path root;
    private final Path profilesDir;
    /** 非空时固定使用该档案，忽略全局 current.txt（多账号并发隔离）。 */
    private final String fixedSlug;

    public Profiles(Path root) {
        this(root, null);
    }

    private Profiles(Path root, String fixedSlug) {
        this.root = root;
        this.profilesDir = root.resolve("profiles");
        this.fixedSlug = fixedSlug;
    }

    /** 固定到某个档案的 Profiles：current() 永远返回该档案，不读写全局 current.txt。 */
    public static Profiles forProfile(Path root, String slug) {
        return new Profiles(root, isValidSlug(slug) ? slug : "default");
    }

    public Path root() { return root; }
    public Path profilesDir() { return profilesDir; }
    public String fixedSlug() { return fixedSlug; }

    /** 当前档案 slug；没有就建 default。 */
    public String currentSlug() throws IOException {
        if (fixedSlug != null) {
            Path dir = resolveSlugDir(fixedSlug);
            if (dir == null) throw new IOException("非法档案 slug：" + fixedSlug);
            if (!Files.isDirectory(dir)) create("默认账号", fixedSlug, false);
            return fixedSlug;
        }
        Path current = profilesDir.resolve("current.txt");
        if (Files.exists(current)) {
            String slug = read(current).trim();
            Path dir = resolveSlugDir(slug);
            if (dir != null && Files.isDirectory(dir)) {
                return slug;
            }
        }
        create("默认账号", "default", true);
        return "default";
    }

    /** slug 必须合法，且解析后仍在 profilesDir 内（防路径穿越 / 绝对路径）。 */
    private Path resolveSlugDir(String slug) {
        if (!isValidSlug(slug)) return null;
        Path base = profilesDir.toAbsolutePath().normalize();
        Path dir = base.resolve(slug).normalize();
        return dir.startsWith(base) ? dir : null;
    }

    /** 当前档案目录。 */
    public Profile current() throws IOException {
        String slug = currentSlug();
        Path dir = profilesDir.resolve(slug);
        if (!Files.isDirectory(dir)) {
            create("默认账号", slug, fixedSlug == null);
        }
        return new Profile(slug, dir);
    }

    /** 新建档案。 */
    public Profile create(String name, String slug, boolean activate) throws IOException {
        Files.createDirectories(profilesDir);
        String base = (slug == null || slug.isBlank()) ? safeSlug(name) : safeSlug(slug);
        if (base.isEmpty()) base = "profile";
        Path dir = profilesDir.resolve(base);
        if (Files.exists(dir)) {
            int i = 2;
            while (Files.exists(profilesDir.resolve(base + "_" + i))) i++;
            dir = profilesDir.resolve(base + "_" + i);
            base = base + "_" + i;
        }
        Files.createDirectories(dir.resolve("state"));
        Files.writeString(dir.resolve("profile.json"),
                "{\"name\":\"" + escape(name == null || name.isBlank() ? base : name)
                        + "\",\"created\":" + System.currentTimeMillis() + "}",
                StandardCharsets.UTF_8);
        Path cfg = dir.resolve("config.ini");
        if (!Files.exists(cfg)) {
            Files.writeString(cfg, Config.DEFAULT_INI, StandardCharsets.UTF_8);
        }
        if (activate) activate(base);
        return new Profile(base, dir);
    }

    public void activate(String slug) throws IOException {
        if (fixedSlug != null) return; // 固定档案模式不修改全局 current.txt
        if (!isValidSlug(slug)) throw new IllegalArgumentException("非法档案 slug：" + slug);
        Files.createDirectories(profilesDir);
        Files.writeString(profilesDir.resolve("current.txt"), slug, StandardCharsets.UTF_8);
    }

    /** 列出所有档案（按创建时间排序），每项 = [slug, name]。 */
    public java.util.List<String[]> listProfiles() throws IOException {
        java.util.List<String[]> out = new java.util.ArrayList<>();
        if (!Files.isDirectory(profilesDir)) return out;
        try (var stream = Files.newDirectoryStream(profilesDir)) {
            for (Path d : stream) {
                if (!Files.isDirectory(d)) continue;
                String name = d.getFileName().toString();
                long created = Files.getLastModifiedTime(d).toMillis();
                Path meta = d.resolve("profile.json");
                if (Files.exists(meta)) {
                    try {
                        Map<String, Object> o = Json.obj(Json.parse(read(meta)));
                        String display = Json.str(o, "name");
                        if (!display.isEmpty()) name = display;
                        String c = Json.str(o, "created");
                        if (!c.isEmpty()) created = Long.parseLong(c);
                    } catch (Exception ignored) {}
                }
                out.add(new String[]{d.getFileName().toString(), name, String.valueOf(created)});
            }
        }
        out.sort((a, b) -> Long.compare(Long.parseLong(a[2]), Long.parseLong(b[2])));
        return out;
    }

    /** 三平台登录态（读文件判断，与 Python has_login 一致）。 */
    public LoginStatus loginStatus() throws IOException {
        Path st = current().dir().resolve("state");
        boolean zhs = Files.exists(st.resolve("cookies.json"));
        boolean icve = Files.exists(st.resolve("session.json")) || Files.exists(st.resolve("mooc_token.json"));
        if (!icve) {
            // 只认 config.ini 的 [auth] 段里的 token/sso_token，且值必须非空
            // （旧正则 \s* 跨行 + 匹配任意 token=，会把 [question_bank] 的空 token 误判为已登录）
            Path cfg = current().dir().resolve("config.ini");
            if (Files.exists(cfg)) {
                boolean inAuth = false;
                for (String line : read(cfg).split("\\R")) {
                    String t = line.trim();
                    if (t.startsWith("[") && t.endsWith("]")) {
                        inAuth = t.equalsIgnoreCase("[auth]");
                        continue;
                    }
                    if (!inAuth) continue;
                    int eq = t.indexOf('=');
                    if (eq <= 0) continue;
                    String key = t.substring(0, eq).trim().toLowerCase();
                    String val = t.substring(eq + 1).trim();
                    if ((key.equals("token") || key.equals("sso_token")) && !val.isEmpty()) { icve = true; break; }
                }
            }
        }
        boolean cx = Files.exists(st.resolve("chaoxing_cookies.txt"));
        return new LoginStatus(zhs, icve, cx);
    }

    private static String safeSlug(String name) {
        if (name == null) return "";
        return name.trim().replaceAll("[<>:\"/\\\\|?*\\x00-\\x1f]", "")
                .replaceAll("\\s+", "_").replaceAll("^\\.+|\\.+$", "");
    }

    /** 校验 slug 能否安全用作档案目录名，防止路径遍历。 */
    public static boolean isValidSlug(String slug) {
        return slug != null && !slug.isBlank() && slug.equals(safeSlug(slug))
                && !slug.equals(".") && !slug.equals("..");
    }

    public static String read(Path p) throws IOException {
        return Files.readString(p, StandardCharsets.UTF_8);
    }

    static String escape(String s) {
        return s.replace("\\", "\\\\").replace("\"", "\\\"");
    }

    public record Profile(String slug, Path dir) {
        public Path configPath() { return dir.resolve("config.ini"); }
        public Path stateDir() { return dir.resolve("state"); }
        public Path logDir() { return dir.resolve("logs"); }
    }

    /** 登录态三态。 */
    public enum LoginState { VALID, EXPIRED, NONE }

    public record LoginStatus(boolean zhs, boolean icve, boolean chaoxing,
                              LoginState zhsState, LoginState icveState, LoginState cxState) {
        /** 兼容旧调用：文件存在即视为有登录态（state=VALID 表示"有凭据"）。 */
        public LoginStatus(boolean zhs, boolean icve, boolean cx) {
            this(zhs, icve, cx,
                    zhs ? LoginState.VALID : LoginState.NONE,
                    icve ? LoginState.VALID : LoginState.NONE,
                    cx ? LoginState.VALID : LoginState.NONE);
        }
        public LoginState state(String platform) {
            return switch (platform) {
                case "zhs" -> zhsState;
                case "icve" -> icveState;
                case "chaoxing" -> cxState;
                default -> LoginState.NONE;
            };
        }
    }
}
