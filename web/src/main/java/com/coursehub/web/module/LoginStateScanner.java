package com.coursehub.web.module;

import com.coursehub.backend.core.Backend;
import com.coursehub.backend.core.Json;
import com.coursehub.backend.core.Json;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/** 登录态扫描器：定时扫描所有账号三平台真实状态并缓存，供账号列表即时显示有效/失效。 */
public final class LoginStateScanner {
    private final Backend backend;
    private final AccountManager accounts;
    private final java.util.function.BiConsumer<String, String> log;
    private final ConcurrentHashMap<String, Map<String, Object>> cache = new ConcurrentHashMap<>();
    private static final long INTERVAL_MS = 3 * 60 * 1000;

    public LoginStateScanner(Backend backend, AccountManager accounts, java.util.function.BiConsumer<String, String> log) {
        this.backend = backend;
        this.accounts = accounts;
        this.log = log;
        refresh();
        ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "login-state-scanner"); t.setDaemon(true); return t;
        });
        timer.scheduleWithFixedDelay(() -> { try { refresh(); } catch (Exception ignored) {} },
                INTERVAL_MS, INTERVAL_MS, TimeUnit.MILLISECONDS);
    }

    /** 立即重扫所有账号。 */
    public void refresh() {
        try {
            for (Map<String, Object> row : backend.verifyAllAccounts()) {
                Map<String, Object> st = new LinkedHashMap<>();
                st.put("zhs", Json.str(row, "zhs"));
                st.put("icve", Json.str(row, "icve"));
                st.put("chaoxing", Json.str(row, "chaoxing"));
                cache.put(Json.str(row, "slug"), st);
            }
        } catch (Exception e) { log.accept("warn", "登录态扫描失败：" + e.getMessage()); }
    }

    /** 账号列表 + 真实登录态覆盖（刚进页面即可区分有效/失效）。 */
    public List<Map<String, Object>> accountsWithRealState() {
        List<Map<String, Object>> out = accounts.list();
        for (Map<String, Object> m : out) {
            Map<String, Object> st = cache.get(Json.str(m, "slug"));
            if (st == null) continue;
            for (String p : new String[]{"zhs", "icve", "chaoxing"}) {
                String v = Json.str(st, p);
                if (!v.isEmpty()) m.put(p, v);
            }
        }
        return out;
    }
}
