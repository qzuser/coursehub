package com.coursehub.backend.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.Test;

/** activate() 必须拒绝非法 slug；currentSlug() 不能跟随绝对路径/路径穿越。 */
public class ProfilesSlugValidationTest {
    @Test
    public void activateRejectsTraversalAndAbsolutePaths() throws Exception {
        Path root = Files.createTempDirectory("profile-slug-activate");
        Profiles profiles = new Profiles(root);
        profiles.create("默认账号", "default", true);

        for (String bad : new String[]{"../outside", "/abs/path", "a/b", "..", "", " ", "a\\b"}) {
            try {
                profiles.activate(bad);
                fail("activate should reject: " + bad);
            } catch (IllegalArgumentException expected) { /* ok */ }
        }
        // 合法 slug 仍可切换
        profiles.create("Alice", "alice", false);
        profiles.activate("alice");
        assertEquals("alice", profiles.currentSlug());
    }

    @Test
    public void currentSlugIgnoresAbsoluteAndTraversalCurrentFile() throws Exception {
        Path root = Files.createTempDirectory("profile-slug-current");
        Profiles profiles = new Profiles(root);
        profiles.create("默认账号", "default", true);
        Path outside = root.resolveSibling("outside-" + System.nanoTime());
        Files.createDirectories(outside);

        // current.txt 被篡改成绝对路径 / 路径穿越时，必须回退到 default。
        Files.writeString(profiles.profilesDir().resolve("current.txt"),
                outside.toString(), StandardCharsets.UTF_8);
        assertEquals("default", profiles.currentSlug());

        Files.writeString(profiles.profilesDir().resolve("current.txt"),
                "../" + outside.getFileName(), StandardCharsets.UTF_8);
        assertEquals("default", profiles.currentSlug());

        // 固定 slug 模式遇到非法 slug 时 forProfile() 已回退为 default，绝不解析到外部目录。
        Profiles fixed = Profiles.forProfile(root, "../outside");
        assertFalse(Profiles.isValidSlug("../outside"));
        assertEquals("default", fixed.currentSlug());
    }
}
