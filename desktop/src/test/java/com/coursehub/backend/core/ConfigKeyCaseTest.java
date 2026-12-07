package com.coursehub.backend.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.Test;

/** Config.set 必须保留配置键的原始大小写，且写入后能立即读到。 */
public class ConfigKeyCaseTest {
    @Test
    public void setPreservesOriginalKeyCaseAndValue() throws Exception {
        Path dir = Files.createTempDirectory("config-key-case");
        Path file = dir.resolve("config.ini");
        Files.writeString(file, "[Sec]\nMiXeD_Key = old\nKeepCase = 1\n", StandardCharsets.UTF_8);

        Config cfg = new Config(file);
        cfg.set("sec", "mixed_key", "new");
        cfg.set("SEC", "keepcase", "2");

        String text = Files.readString(file, StandardCharsets.UTF_8);
        assertTrue(text.contains("MiXeD_Key = new"));
        assertTrue(text.contains("KeepCase = 2"));
        assertEquals("new", cfg.get("Sec", "MiXeD_Key", ""));
        assertEquals("2", cfg.get("Sec", "KeepCase", ""));
    }
}
