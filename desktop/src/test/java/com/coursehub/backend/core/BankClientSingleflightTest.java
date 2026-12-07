package com.coursehub.backend.core;

import static org.junit.Assert.assertEquals;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Test;

/** 同一题干的并发查询必须合并为一次实际查询；缓存命中与原子落盘不能被破坏。 */
public class BankClientSingleflightTest {
    @Test
    public void concurrentIdenticalQueriesShareOneFetch() throws Exception {
        Path stateDir = Files.createTempDirectory("coursehub-bank-singleflight");
        String title = "并发题目-" + System.nanoTime();
        AtomicInteger calls = new AtomicInteger();
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        BankClient bank = new BankClient("token", stateDir, true, (t, qtype) -> {
            calls.incrementAndGet();
            entered.countDown();
            try {
                release.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return "共用答案";
        });

        final int n = 8;
        ExecutorService pool = Executors.newFixedThreadPool(n);
        String[] results = new String[n];
        for (int i = 0; i < n; i++) {
            final int idx = i;
            pool.submit(() -> results[idx] = bank.query(title, 1));
        }
        assertEquals(true, entered.await(5, TimeUnit.SECONDS));
        Thread.sleep(30);
        release.countDown();
        pool.shutdown();
        assertEquals(true, pool.awaitTermination(10, TimeUnit.SECONDS));

        assertEquals(1, calls.get());
        for (String result : results) assertEquals("共用答案", result);
    }

    @Test
    public void cacheHitSkipsFetchAndDifferentKeysDoNotBlock() throws Exception {
        Path stateDir = Files.createTempDirectory("coursehub-bank-cache");
        String titleA = "A-" + System.nanoTime();
        String titleB = "B-" + System.nanoTime();
        AtomicInteger calls = new AtomicInteger();
        BankClient bank = new BankClient("token", stateDir, true, (t, qtype) -> {
            calls.incrementAndGet();
            return "答案:" + t;
        });

        assertEquals("答案:" + titleA, bank.query(titleA, 1));
        assertEquals("答案:" + titleA, bank.query(titleA, 1));
        assertEquals(1, calls.get());
        assertEquals("答案:" + titleB, bank.query(titleB, 1));
        assertEquals(2, calls.get());

        // 缓存写入本地文件，重载后仍可命中。
        assertEquals(true, Files.exists(stateDir.resolve("question-bank.json")));
        BankClient reloaded = new BankClient("token", stateDir, true, (t, q) -> {
            throw new AssertionError("缓存命中不应触发查询");
        });
        assertEquals("答案:" + titleA, reloaded.query(titleA, 1));
    }

    @Test
    public void emptyAnswerIsCachedButFailureIsNot() throws Exception {
        Path stateDir = Files.createTempDirectory("coursehub-bank-empty");
        AtomicInteger calls = new AtomicInteger();
        BankClient bank = new BankClient("token", stateDir, true, (title, qtype) -> {
            int n = calls.incrementAndGet();
            return n == 1 ? "" : "恢复答案";
        });
        assertEquals("", bank.query("无答案题", 1));
        assertEquals("", bank.query("无答案题", 1));
        assertEquals(1, calls.get());
    }
}
