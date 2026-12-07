package com.coursehub.web.module;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.Test;

/** 取消后任务体即便继续跑完，终态也不能被覆盖回 done。 */
public class TaskQueueCancelTest {

    @Test
    public void cancelSurvivesLateCompletion() throws Exception {
        TaskQueue q = new TaskQueue(1);
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        TaskQueue.Task t = q.submit("test", "brush", "default", task -> {
            started.countDown();
            try { release.await(5, TimeUnit.SECONDS); }
            catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            task.progress = 90;
        });
        assertTrue(started.await(5, TimeUnit.SECONDS));

        assertTrue(q.cancel(t.id));
        release.countDown();
        t.future.get(5, TimeUnit.SECONDS);

        assertEquals("cancelled", t.status);
        assertEquals(1, (int) Integer.parseInt(String.valueOf(q.stats().get("cancelled"))));
        assertFalse("重复取消应返回 false", q.cancel(t.id));
    }

    @Test
    public void cancelQueuedTaskPreventsRunningLabel() throws Exception {
        TaskQueue q = new TaskQueue(1);
        CountDownLatch first = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        q.submit("blocker", "brush", "default", task -> {
            first.countDown();
            try { release.await(5, TimeUnit.SECONDS); }
            catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        });
        assertTrue(first.await(5, TimeUnit.SECONDS));

        TaskQueue.Task queued = q.submit("queued", "brush", "default", task -> {});
        assertTrue(q.cancel(queued.id));
        release.countDown();
        queued.future.get(5, TimeUnit.SECONDS);

        assertEquals("cancelled", queued.status);
    }
}
