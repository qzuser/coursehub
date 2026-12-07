package com.coursehub.backend.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.Test;

/** 固定档案 Backend 必须读自己的登录态，不能读全局 current.txt。 */
public class ProfileIsolationTest {
    @Test
    public void fixedBackendReadsOwnStateWithoutTouchingGlobalCurrent() throws Exception {
        Path root = Files.createTempDirectory("profile-isolation");

        // 建两个档案，各写各的 cookie；current.txt 明确指向 default
        Profiles global = new Profiles(root);
        Profiles.Profile alice = global.create("Alice", "alice", false);
        Files.writeString(alice.stateDir().resolve("cookies.json"), "[]", StandardCharsets.UTF_8);
        global.create("默认账号", "default", true);
        assertEquals("default", global.currentSlug());

        Backend aliceBackend = new Backend(root, null, "alice");
        Backend defaultBackend = new Backend(root, null, "default");

        // 固定档案模式：各自读到自己的档案，且 loginStatus 反映各自文件
        assertEquals("alice", aliceBackend.currentProfile());
        assertEquals("default", defaultBackend.currentProfile());
        assertTrue(aliceBackend.loginStatus().zhs());
        assertFalse(defaultBackend.loginStatus().zhs());

        // 固定档案的 switchProfile 不能改动全局 current.txt
        aliceBackend.switchProfile("default");
        assertEquals("default", global.currentSlug());
        assertEquals("alice", aliceBackend.currentProfile());
    }
}
