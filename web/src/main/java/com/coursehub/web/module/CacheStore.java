package com.coursehub.web.module;

import com.coursehub.backend.core.Json;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** 服务端缓存：课程/作业扫描结果按档案落盘，刷新页面秒回且不丢。 */
public final class CacheStore {
    private final java.util.function.Function<String, Path> stateDirOf;

    /** stateDirOf(slug) 返回该档案 state 目录；返回 null 表示非法档案。 */
    public CacheStore(java.util.function.Function<String, Path> stateDirOf) {
        this.stateDirOf = stateDirOf;
    }

    /** 档案 state 目录下指定缓存文件的路径。 */
    public Path path(String slug, String fileName) {
        Path dir = stateDirOf.apply(slug);
        return dir == null ? null : dir.resolve(fileName);
    }

    public List<Object> read(Path p) {
        if (p == null || !Files.exists(p)) return List.of();
        try {
            return new ArrayList<>(Json.arr(Json.parse(Files.readString(p, StandardCharsets.UTF_8))));
        } catch (Exception e) { return List.of(); }
    }

    public void write(Path p, List<Map<String, Object>> rows) {
        if (p == null) return;
        try {
            Files.createDirectories(p.getParent());
            Files.writeString(p, Json.stringify(rows), StandardCharsets.UTF_8);
        } catch (Exception ignored) {}
    }
}
