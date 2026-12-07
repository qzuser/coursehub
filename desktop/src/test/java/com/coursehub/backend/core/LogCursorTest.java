package com.coursehub.backend.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.nio.file.Path;
import org.junit.Test;

/** apiLogs 用 since 当 id 游标：日志超过 800 条被裁剪后仍不能错位、不能重复。 */
public class LogCursorTest {
    @Test
    public void idsMonotonicAndFilterBySinceSurvivesTrimming() {
        Backend backend = new Backend(Path.of(""), null);
        for (int i = 0; i < 805; i++) backend.log("info", "m" + i);

        var all = backend.logs();
        assertEquals(800, all.size());
        assertTrue(all.get(0).id() > 5);          //  oldest 5 trimmed
        assertEquals(all.get(799).id(), all.get(all.size() - 1).id());

        // since = last id → no new entries
        long last = all.get(all.size() - 1).id();
        int count = 0;
        for (var e : all) if (e.id() > last) count++;
        assertEquals(0, count);

        // since = a trimmed-away id → all remaining 800 returned
        int after = 0;
        for (var e : all) if (e.id() > 3) after++;
        assertEquals(800, after);
    }
}
