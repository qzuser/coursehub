package com.coursehub.backend.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.junit.Test;

/** QR 会话必须有上限且可取消/清理，避免反复打开二维码导致会话与线程堆积。 */
public class QrSessionLifecycleTest {
    @SuppressWarnings("unchecked")
    private static ConcurrentHashMap<String, ?> sessionsOf(Object mgr) throws Exception {
        Field f = mgr.getClass().getDeclaredField("sessions");
        f.setAccessible(true);
        return (ConcurrentHashMap<String, ?>) f.get(mgr);
    }

    @Test
    public void zhsSessionsAreCappedAndCanBeCancelled() throws Exception {
        Path root = Files.createTempDirectory("coursehub-qr-cap");
        QrLogin mgr = new QrLogin(new Backend(root, null));
        // 不实际登录：只验证会话登记/上限/取消，start 会尝试网络但很快失败（离线）。
        String first = null;
        for (int i = 0; i < 20; i++) {
            QrLogin.Session s = mgr.start("default");
            assertNotNull(s);
            if (i == 0) first = s.id;
        }
        Map<String, ?> sessions = sessionsOf(mgr);
        assertTrue("session 数量应受上限约束，实际 " + sessions.size(), sessions.size() <= 16);

        // 取消一个存在的会话必须立刻移除。
        String live = sessions.keySet().iterator().next();
        mgr.cancel(live);
        assertNull(mgr.poll(live));
        // 幂等：重复取消/空 id 不抛异常。
        mgr.cancel(live);
        mgr.cancel("");
        assertNotNull(first);
    }

    @Test
    public void cxSessionsAreCappedAndCanBeCancelled() throws Exception {
        Path root = Files.createTempDirectory("coursehub-cxqr-cap");
        CxLogin mgr = new CxLogin(new Backend(root, null));
        for (int i = 0; i < 20; i++) {
            CxLogin.Session s = mgr.startQr("default");
            assertNotNull(s);
        }
        Map<String, ?> sessions = sessionsOf(mgr);
        assertTrue("session 数量应受上限约束，实际 " + sessions.size(), sessions.size() <= 16);

        String live = sessions.keySet().iterator().next();
        mgr.cancel(live);
        assertNull(mgr.poll(live));
        mgr.cancel(live);
        mgr.cancel("");
    }

    @Test
    public void pollingUnknownSessionReturnsNull() throws Exception {
        Path root = Files.createTempDirectory("coursehub-qr-missing");
        QrLogin zhs = new QrLogin(new Backend(root, null));
        CxLogin cx = new CxLogin(new Backend(root, null));
        assertNull(zhs.poll("Q-does-not-exist"));
        assertNull(cx.poll("CXQ-does-not-exist"));
        assertEquals(0, sessionsOf(zhs).size());
        assertEquals(0, sessionsOf(cx).size());
    }
}
