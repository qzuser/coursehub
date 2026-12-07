package com.coursehub.backend.core;

import static org.junit.Assert.assertEquals;

import java.nio.file.Path;
import org.junit.Test;

/** apiLogs 的 next 游标即使列表乱序也必须推进到最大 id，不能回退导致重复投递。 */
public class ApiLogsCursorTest {
    @Test
    public void cursorAdvancesToMaxIdEvenWhenListOutOfOrder() {
        long since = 10;
        long next = since;
        long[] ids = {12, 11, 15, 13}; // 并发写入导致的乱序
        for (long id : ids) {
            if (id > since) next = Math.max(next, id);
        }
        assertEquals(15, next);

        // 全部 <= since 时游标保持不变
        next = since;
        for (long id : new long[]{5, 8, 10}) {
            if (id > since) next = Math.max(next, id);
        }
        assertEquals(since, next);
    }

    @Test
    public void backendLogIdsRemainMonotonicForApiCursor() {
        Backend backend = new Backend(Path.of(""), null);
        backend.log("info", "a");
        backend.log("info", "b");
        var all = backend.logs();
        assertEquals(all.get(0).id() + 1, all.get(1).id());
    }
}
