package com.coursehub.backend.core

import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals

class ConfigWriteTest {
    @Test
    fun settingsUpdatesWriteConfigValues() {
        val dir: Path = Files.createTempDirectory("coursehub-settings-test")
        val cfg = Config(dir.resolve("config.ini"))
        cfg.ensure()
        cfg.set("homework", "require_all", "false")
        cfg.set("question_bank", "enabled", "false")
        cfg.set("plats", "zhs_jobs", "1")
        cfg.set("plats", "zhs_speed", "9")
        cfg.set("plats", "chaoxing_jobs", "6")
        cfg.set("stealth", "device_tag", "custom")

        val reloaded = Config(dir.resolve("config.ini"))
        assertEquals(false, reloaded.getBool("homework", "require_all", true))
        assertEquals(false, reloaded.getBool("question_bank", "enabled", true))
        assertEquals(1, reloaded.getInt("plats", "zhs_jobs", 4))
        assertEquals(9.0, reloaded.getDouble("plats", "zhs_speed", 4.0))
        assertEquals(6, reloaded.getInt("plats", "chaoxing_jobs", 4))
        assertEquals("custom", reloaded.get("stealth", "device_tag", "zhs"))
    }
}
