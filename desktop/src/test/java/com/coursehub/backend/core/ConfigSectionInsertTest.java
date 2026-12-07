package com.coursehub.backend.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.Test;

/** Config.set 追加新键时，必须落在目标段里，而不是下一个段或文件末尾。 */
public class ConfigSectionInsertTest {
    @Test
    public void newKeyInsertedBeforeNextSectionHeader() throws Exception {
        Path dir = Files.createTempDirectory("config-section-insert");
        Path file = dir.resolve("config.ini");
        Files.writeString(file, "[common]\njobs = 1\n\n[stealth]\nadaptive = true\n\n[plats]\nzhs_jobs = 1\n",
                StandardCharsets.UTF_8);
        Config cfg = new Config(file);

        cfg.set("common", "new_key", "42");
        String text = Files.readString(file, StandardCharsets.UTF_8);
        assertTrue("new key must be inside [common], before [stealth]",
                text.indexOf("new_key = 42") < text.indexOf("[stealth]"));
        assertTrue(text.indexOf("new_key = 42") > text.indexOf("[common]"));
        assertEquals("42", cfg.get("common", "new_key", ""));

        // 最后一段没有下一节头：追加到 EOF 即属于该段
        cfg.set("plats", "extra", "7");
        assertEquals("7", cfg.get("plats", "extra", ""));
        text = Files.readString(file, StandardCharsets.UTF_8);
        assertTrue(text.indexOf("extra = 7") > text.indexOf("[plats]"));
    }

    @Test
    public void brandNewSectionAndKeyAreAppendedTogether() throws Exception {
        Path dir = Files.createTempDirectory("config-new-section");
        Path file = dir.resolve("config.ini");
        Files.writeString(file, "[common]\njobs = 1\n", StandardCharsets.UTF_8);
        Config cfg = new Config(file);
        cfg.set("fresh", "key", "value");
        String text = Files.readString(file, StandardCharsets.UTF_8);
        assertTrue(text.contains("[fresh]"));
        assertTrue(text.indexOf("key = value") > text.indexOf("[fresh]"));
        assertTrue(text.indexOf("key = value") > text.indexOf("[common]"));
        assertEquals("value", cfg.get("fresh", "key", ""));
    }
}
