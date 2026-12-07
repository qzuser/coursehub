package com.coursehub.backend.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import org.junit.Test;

public class JsonParserTest {
    @Test
    public void invalidLiteralRejected() {
        try { Json.parse("trueX"); fail("trueX should be rejected"); }
        catch (IllegalArgumentException expected) { /* ok */ }
        assertEquals(Boolean.TRUE, Json.parse("true"));
        assertEquals(Boolean.FALSE, Json.parse("false"));
        assertEquals(null, Json.parse("null"));
    }

    @Test
    public void leadingWhitespaceBeforeNumberSkipped() {
        Object n = Json.parse("  42");
        assertEquals(42L, ((Number) n).longValue());
        assertTrue(Json.parse("{\"a\":  -7}") instanceof java.util.Map);
    }

    @Test
    public void invalidNumberCharAdvancesIndex() {
        // 非法字符不应让解析卡死或抛异常；宽松模式下返回 0 并推进
        Object v = Json.parse("[?]");
        assertEquals(0L, ((Number) Json.arr(v).get(0)).longValue());
    }
}
