package com.coursehub.backend.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Test;

/** Config.set() 的读-改-写必须串行：并发设置不同键不能互相覆盖。 */
public class ConfigConcurrentWriteTest {
    @Test
    public void concurrentSetsKeepEveryKey() throws Exception {
        Path dir = Files.createTempDirectory("coursehub-config-concurrent");
        Config cfg = new Config(dir.resolve("config.ini"));
        cfg.ensure();

        final int threads = 8;
        final int perThread = 12;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        AtomicInteger failures = new AtomicInteger();
        for (int t = 0; t < threads; t++) {
            final int tid = t;
            pool.submit(() -> {
                try {
                    start.await();
                    for (int i = 0; i < perThread; i++) {
                        cfg.set("plats", "probe_" + tid + "_" + i, "v" + tid + "_" + i);
                    }
                } catch (Exception e) {
                    failures.incrementAndGet();
                }
            });
        }
        start.countDown();
        pool.shutdown();
        assertTrue(pool.awaitTermination(20, TimeUnit.SECONDS));
        assertEquals(0, failures.get());

        Config reload = new Config(dir.resolve("config.ini"));
        for (int t = 0; t < threads; t++) {
            for (int i = 0; i < perThread; i++) {
                String key = "probe_" + t + "_" + i;
                assertEquals("v" + t + "_" + i, reload.get("plats", key, "MISSING"));
            }
        }
    }

    @Test
    public void concurrentSetsToSameKeyLeaveOneCompleteValue() throws Exception {
        Path dir = Files.createTempDirectory("coursehub-config-samekey");
        Config cfg = new Config(dir.resolve("config.ini"));
        cfg.ensure();

        ExecutorService pool = Executors.newFixedThreadPool(6);
        CountDownLatch start = new CountDownLatch(1);
        AtomicInteger failures = new AtomicInteger();
        for (int i = 0; i < 6; i++) {
            final String value = "value-" + i;
            pool.submit(() -> {
                try {
                    start.await();
                    cfg.set("homework", "require_all", value);
                } catch (InterruptedException | java.io.IOException e) {
                    failures.incrementAndGet();
                }
            });
        }
        start.countDown();
        pool.shutdown();
        assertTrue(pool.awaitTermination(20, TimeUnit.SECONDS));
        assertEquals(0, failures.get());

        String text = Files.readString(dir.resolve("config.ini"));
        // 只有一行 require_all，且值是完整的候选值之一，不能是交错损坏的内容。
        int lines = 0;
        boolean valid = false;
        for (String line : text.split("\\R")) {
            if (line.trim().toLowerCase().startsWith("require_all")) {
                lines++;
                valid = line.matches("(?i)require_all\\s*=\\s*value-[0-5]");
            }
        }
        assertEquals(1, lines);
        assertTrue(valid);
    }
}
