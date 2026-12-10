package com.coursehub.backend.platform;

/** 上报限速器（移植自 chaoxing api/base.py RateLimiter）。
 *  video_log_limiter = RateLimiter(2)，每次 limit_rate(random_time=true, random_max=2)：
 *  base_wait = max(last_call + interval - now, 0) + random(0, 2)，保证上报间隔 ≥2s 且随机抖动，
 *  避免学习通"上报进度极其容易卡验证码"的风控。 */
public final class RateLimiter {
    private final long intervalMs;
    private volatile long lastCall = 0;
    public RateLimiter(double intervalSec) { this.intervalMs = (long)(intervalSec * 1000); }

    /** @return 实际等待毫秒数。 */
    public long limitRate(boolean randomTime, double randomMaxSec) {
        long wait;
        synchronized (this) {
            long now = System.currentTimeMillis();
            long base = Math.max(lastCall + intervalMs - now, 0);
            long extra = randomTime ? (long)(Math.random() * randomMaxSec * 1000) : 0;
            wait = base + extra;
            lastCall = now + wait;
        }
        if (wait > 0) try { Thread.sleep(wait); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        return wait;
    }
}
