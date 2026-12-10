package com.coursehub.backend.core;

import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;

/** 手动题库：题干→答案，存 web-data/manual-answers.json。题库和 AI 都查不到时使用。 */
public final class ManualBank {
    private final Path file;
    public ManualBank(Path root) { this.file = root.resolve("web-data").resolve("manual-answers.json"); }
    public Path file() { return file; }

    private static String norm(String s) {
        return s == null ? "" : s.replaceAll("<[^>]+>", "").replaceAll("\\s+", "")
                .replaceAll("[。.，,；;：:?？、]", "").toLowerCase();
    }
    private Map<String, String> load() {
        Map<String, String> out = new LinkedHashMap<>();
        try {
            if (!Files.exists(file)) return out;
            for (var e : Json.obj(Json.parse(Files.readString(file, StandardCharsets.UTF_8))).entrySet())
                out.put(norm(e.getKey()), String.valueOf(e.getValue()));
        } catch (Exception ignored) {}
        return out;
    }
    public Map<String, String> all() { return load(); }
    public String get(String title) {
        String n = norm(title); if (n.isEmpty()) return "";
        Map<String, String> m = load();
        if (!m.getOrDefault(n, "").isEmpty()) return m.get(n);
        for (var e : m.entrySet())
            if (!e.getValue().isEmpty() && (n.contains(e.getKey()) || e.getKey().contains(n))) return e.getValue();
        return "";
    }
    public void put(String title, String answer) {
        Map<String, String> m = load();
        if (answer == null || answer.isEmpty()) m.remove(norm(title)); else m.put(norm(title), answer);
        save(m);
    }
    private void save(Map<String, String> m) {
        try {
            Files.createDirectories(file.getParent());
            Map<String, Object> o = new LinkedHashMap<>(m);
            Files.writeString(file, Json.stringify(o), StandardCharsets.UTF_8);
        } catch (Exception ignored) {}
    }
}
