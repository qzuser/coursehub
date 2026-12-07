package com.coursehub.backend.core;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** 统一配置读写（对应 Python app/backend/config.py 的 ini 逐行替换）。 */
public final class Config {
    public static final String DEFAULT_INI = """
            [common]
            jobs = 1
            speed = 2.0
            threshold = 0.91
            delay = 0.4
            stagger = 2.0
            unblock_wait = 900

            [stealth]
            adaptive = true
            rest_every = 6
            rest_seconds = 15-30
            night_off = false
            night_from = 0
            night_to = 6
            max_per_day = 0
            device_tag = zhs

            [ai]
            learn_optional = true
            video_threshold = 90

            [homework]
            enable = false
            threshold = 100
            max_submit = 2
            require_all = true

            [plats]
            zhs_speed = 2.0
            zhs_jobs = 1
            icve_speed = 1.0
            icve_jobs = 3
            chaoxing_speed = 1.0
            chaoxing_jobs = 4

            [chaoxing]
            username =
            password =

            [question_bank]
            enabled = true
            token =
            url = https://tk.enncy.cn/query

            [output]
            verbose = false
            color = true
            """;

    private final Path path;

    /** Serialize read-modify-write of the ini file so concurrent set() calls cannot lose each other's keys. */
    private static final Object WRITE_LOCK = new Object();

    public Config(Path path) {
        this.path = path;
    }

    public Path path() { return path; }

    public void ensure() throws IOException {
        if (!Files.exists(path)) {
            Files.createDirectories(path.getParent());
            Files.writeString(path, DEFAULT_INI, StandardCharsets.UTF_8);
        }
    }

    /** 读取 [section] key 的值。 */
    public String get(String section, String key, String def) {
        try {
            return getRaw(Profiles.read(path), section, key).orElse(def);
        } catch (IOException e) {
            return def;
        }
    }

    public int getInt(String section, String key, int def) {
        try {
            return Integer.parseInt(get(section, key, String.valueOf(def)).trim());
        } catch (NumberFormatException e) {
            return def;
        }
    }

    public double getDouble(String section, String key, double def) {
        try {
            return Double.parseDouble(get(section, key, String.valueOf(def)).trim());
        } catch (NumberFormatException e) {
            return def;
        }
    }

    public boolean getBool(String section, String key, boolean def) {
        String v = get(section, key, "").trim().toLowerCase();
        if (v.equals("true") || v.equals("1") || v.equals("yes")) return true;
        if (v.equals("false") || v.equals("0") || v.equals("no")) return false;
        return def;
    }

    /** 逐行替换某个键值，保留注释和段顺序。 */
    public void set(String section, String key, String value) throws IOException {
        synchronized (WRITE_LOCK) {
            ensure();
            String[] lines = Profiles.read(path).split("\\R", -1);
            String sec = "";
            boolean done = false;
            for (int i = 0; i < lines.length; i++) {
                String s = lines[i].trim();
                if (s.startsWith("[") && s.endsWith("]")) {
                    sec = s.substring(1, s.length() - 1).trim().toLowerCase();
                    continue;
                }
                if (s.startsWith(";") || s.startsWith("#") || !s.contains("=")) continue;
                String originalKey = s.split("=", 2)[0].trim();
                String k = originalKey.toLowerCase();
                if (sec.equals(section.toLowerCase()) && k.equals(key.toLowerCase())) {
                    lines[i] = originalKey + " = " + value;
                    done = true;
                }
            }
            if (!done) {
                // 追加到对应段（没有段就新建）
                int nextSec = -1;
                boolean hasSec = false;
                for (int i = 0; i < lines.length; i++) {
                    String s = lines[i].trim();
                    if (!s.startsWith("[") || !s.endsWith("]")) continue;
                    if (s.substring(1, s.length() - 1).trim().equalsIgnoreCase(section)) {
                        hasSec = true;
                    } else if (hasSec) {
                        nextSec = i; // 下一个段标题：新键必须插在它之前
                        break;
                    }
                }
                String[] out;
                if (!hasSec) {
                    out = new String[lines.length + 2];
                    System.arraycopy(lines, 0, out, 0, lines.length);
                    // 没有该段：追加到文件末尾，键放在段标题之后
                    out[lines.length] = "[" + section + "]";
                    out[lines.length + 1] = key + " = " + value;
                } else {
                    // 段已存在但键不存在：插到下一个段之前（本段最后），没有下一段才追加到 EOF。
                    int insertAt = nextSec >= 0 ? nextSec : lines.length;
                    out = new String[lines.length + 1];
                    System.arraycopy(lines, 0, out, 0, insertAt);
                    out[insertAt] = key + " = " + value;
                    System.arraycopy(lines, insertAt, out, insertAt + 1, lines.length - insertAt);
                }
                lines = out;
            }
            Path tmp = Files.createTempFile(path.getParent(), ".config-", ".tmp");
            try {
                Files.writeString(tmp, String.join("\n", lines), StandardCharsets.UTF_8);
                try {
                    Files.move(tmp, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                } catch (java.nio.file.AtomicMoveNotSupportedException e) {
                    Files.move(tmp, path, StandardCopyOption.REPLACE_EXISTING);
                }
            } finally {
                Files.deleteIfExists(tmp);
            }
        }
    }

    private static java.util.Optional<String> getRaw(String text, String section, String key) {
        String sec = "";
        Pattern keyPat = Pattern.compile("^\\s*" + Pattern.quote(key) + "\\s*=\\s*(.*)$",
                Pattern.CASE_INSENSITIVE);
        for (String line : text.split("\\R")) {
            String s = line.trim();
            if (s.startsWith("[") && s.endsWith("]")) {
                sec = s.substring(1, s.length() - 1).trim().toLowerCase();
                continue;
            }
            if (sec.equalsIgnoreCase(section)) {
                Matcher m = keyPat.matcher(line);
                if (m.matches()) return java.util.Optional.of(m.group(1));
            }
        }
        return java.util.Optional.empty();
    }

    /** 读 state/secrets.ini 里的凭据。 */
    public String secret(String section, String key) {
        Path p = path.getParent().resolve("state").resolve("secrets.ini");
        if (!Files.exists(p)) return "";
        try {
            return getRaw(Profiles.read(p), section, key).orElse("");
        } catch (IOException e) {
            return "";
        }
    }
}
