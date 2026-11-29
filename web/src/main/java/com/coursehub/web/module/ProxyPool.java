package com.coursehub.web.module;

import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import com.coursehub.backend.core.Json;

/** Web 独有：代理池，支持 round-robin/random/least-used 三策略与健康检查。 */
public final class ProxyPool {
    private final Path file;
    private final List<Map<String, Object>> proxies = new CopyOnWriteArrayList<>();
    private String strategy = "round-robin";
    private int rr = 0;

    public ProxyPool(Path file) {
        this.file = file;
        load();
    }

    private void load() {
        try {
            if (!Files.exists(file)) return;
            Map<String, Object> o = Json.obj(Json.parse(Files.readString(file, java.nio.charset.StandardCharsets.UTF_8)));
            strategy = Json.str(o, "strategy", "round-robin");
            for (Object x : Json.arr(o.get("proxies"))) proxies.add(Json.obj(x));
        } catch (Exception ignored) {}
    }

    private void save() {
        try {
            Files.createDirectories(file.getParent());
            Map<String, Object> o = new LinkedHashMap<>();
            o.put("strategy", strategy); o.put("proxies", proxies);
            Files.writeString(file, Json.stringify(o), java.nio.charset.StandardCharsets.UTF_8);
        } catch (Exception ignored) {}
    }

    public boolean add(String address) {
        if (address == null || address.isBlank()) return false;
        for (var p : proxies) if (address.equals(p.get("address"))) return false;
        proxies.add(Json.map("address", address, "alive", false, "latency_ms", -1, "use_count", 0));
        save(); return true;
    }

    public Map<String, Object> importBatch(String text) {
        int added = 0;
        if (text != null) for (String line : text.split("\\r?\\n")) {
            if (add(line.trim())) added++;
        }
        return Json.map("ok", true, "added", added);
    }

    public boolean remove(String address) {
        boolean r = proxies.removeIf(p -> address.equals(p.get("address")));
        if (r) save(); return r;
    }

    public void setStrategy(String s) { if (s != null && !s.isBlank()) { strategy = s; save(); } }
    public String strategy() { return strategy; }

    public List<Map<String, Object>> checkAll(int timeoutMs) {
        for (var p : proxies) {
            String addr = Json.str(p, "address");
            long t0 = System.currentTimeMillis();
            boolean ok = false;
            try {
                String host = addr.split(":")[0];
                int port = addr.contains(":") ? Integer.parseInt(addr.split(":")[1]) : 80;
                try (java.net.Socket sk = new java.net.Socket()) {
                    sk.connect(new java.net.InetSocketAddress(host, port), timeoutMs);
                    ok = sk.isConnected();
                }
            } catch (Exception ignored) {}
            p.put("alive", ok);
            p.put("latency_ms", ok ? (int)(System.currentTimeMillis() - t0) : -1);
        }
        save();
        return proxies;
    }

    /** 取一个可用代理地址（给刷课用）；无可用返回 null。 */
    public String pick() {
        List<Map<String, Object>> alive = new ArrayList<>();
        for (var p : proxies) if (Boolean.TRUE.equals(p.get("alive"))) alive.add(p);
        if (alive.isEmpty()) return null;
        Map<String, Object> chosen;
        switch (strategy) {
            case "random" -> chosen = alive.get(new Random().nextInt(alive.size()));
            case "least-used" -> {
                chosen = alive.get(0);
                for (var p : alive) if (Json.num(p, "use_count", 0) < Json.num(chosen, "use_count", 0)) chosen = p;
            }
            default -> chosen = alive.get(Math.abs(rr++) % alive.size());
        }
        chosen.put("use_count", Json.num(chosen, "use_count", 0) + 1);
        return Json.str(chosen, "address");
    }

    public Map<String, Object> stats() {
        int alive = 0;
        for (var p : proxies) if (Boolean.TRUE.equals(p.get("alive"))) alive++;
        return Json.map("total", proxies.size(), "alive", alive, "strategy", strategy);
    }

    public List<Map<String, Object>> list() { return proxies; }
}
