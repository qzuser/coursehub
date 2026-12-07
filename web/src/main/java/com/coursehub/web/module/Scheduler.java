package com.coursehub.web.module;

import com.coursehub.backend.core.Json;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.BiConsumer;

/** Web 独有：计划任务（cron 简表达式：daily@HH:mm / every@Nm / weekly@DOW@HH:mm）。 */
public final class Scheduler {
    private final Path file;
    private final List<Map<String, Object>> rules = new CopyOnWriteArrayList<>();
    private final BiConsumer<String, Map<String, Object>> dispatcher;
    private final ScheduledExecutorService timer = Executors.newScheduledThreadPool(1);
    /** 每条规则上次触发所在的分钟（yyyy-MM-dd HH:mm）；tick 每 30s，同一分钟只放行一次。 */
    private final Map<String, String> lastFired = new ConcurrentHashMap<>();

    public Scheduler(Path file, TaskQueue queue, BiConsumer<String, Map<String, Object>> dispatcher) {
        this.file = file;
        this.dispatcher = dispatcher;
        load();
        timer.scheduleAtFixedRate(this::tick, 30, 30, TimeUnit.SECONDS);
    }

    private void load() {
        try {
            if (!Files.exists(file)) return;
            Map<String, Object> o = Json.obj(Json.parse(Files.readString(file, java.nio.charset.StandardCharsets.UTF_8)));
            for (Object x : Json.arr(o.get("items"))) rules.add(Json.obj(x));
        } catch (Exception ignored) {}
    }

    private void save() {
        try {
            Files.createDirectories(file.getParent());
            Files.writeString(file, Json.stringify(Json.map("items", rules)), java.nio.charset.StandardCharsets.UTF_8);
        } catch (Exception ignored) {}
    }

    public Map<String, Object> create(Map<String, Object> data) {
        String id = "S" + System.currentTimeMillis();
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("id", id);
        r.put("name", Json.str(data, "name"));
        r.put("type", Json.str(data, "type", "daily"));
        r.put("expr", Json.str(data, "expr"));
        r.put("action", Json.str(data, "action", "brush"));
        Object payload = data.get("payload");
        r.put("payload", payload == null ? Json.map() : payload);
        r.put("enabled", true);
        rules.add(r); save();
        return r;
    }

    public boolean remove(String id) {
        boolean ok = rules.removeIf(r -> id.equals(r.get("id")));
        if (ok) lastFired.remove(id);
        if (ok) save(); return ok;
    }

    public boolean toggle(String id, boolean enabled) {
        for (var r : rules) if (id.equals(r.get("id"))) { r.put("enabled", enabled); save(); return true; }
        return false;
    }

    public List<Map<String, Object>> list() { return rules; }

    private void tick() {
        java.time.LocalDateTime now = java.time.LocalDateTime.now();
        String hhmm = String.format("%02d:%02d", now.getHour(), now.getMinute());
        String day = now.toLocalDate().toString();
        String minute = day + " " + hhmm;
        for (var r : rules) {
            if (!Boolean.TRUE.equals(r.get("enabled"))) continue;
            String id = Json.str(r, "id");
            String type = Json.str(r, "type"), expr = Json.str(r, "expr");
            boolean fire = switch (type) {
                case "daily" -> expr.equals(hhmm);
                case "weekly" -> {
                    String[] parts = expr.split("@");
                    String dow = now.getDayOfWeek().getDisplayName(java.time.format.TextStyle.SHORT, java.util.Locale.ENGLISH);
                    yield parts.length == 2 && parts[0].equalsIgnoreCase(dow) && parts[1].equals(hhmm);
                }
                case "interval" -> {
                    try { yield now.getMinute() % Math.max(1, Integer.parseInt(expr)) == 0 && now.getSecond() < 35; }
                    catch (Exception e) { yield false; }
                }
                default -> false;
            };
            if (!fire) continue;
            // tick 每 30 秒一次，daily/weekly 只看 HH:mm，同一分钟会命中两次；
            // 用「上次触发分钟」去重，禁用后再启用也允许重新触发。
            if (minute.equals(lastFired.get(id))) continue;
            lastFired.put(id, minute);
            @SuppressWarnings("unchecked")
            Map<String, Object> payload = (Map<String, Object>) r.get("payload");
            Map<String, Object> p = payload == null ? new LinkedHashMap<>() : new LinkedHashMap<>(payload);
            p.put("name", Json.str(r, "name"));
            try { dispatcher.accept(Json.str(r, "action", "brush"), p); }
            catch (Exception ignored) {}
        }
    }
}
