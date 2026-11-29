package com.coursehub.backend.core;

import java.util.List;
import java.util.function.BiConsumer;

/** 平台服务统一接口（对应 Python service.py 的 PlatformService）。 */
public interface PlatformService {
    String key();
    String label();
    boolean loggedIn();
    List<CourseRow> courses(boolean deep) throws Exception;
    void brush(List<CourseRow> rows, ProgressFn onProgress) throws Exception;

    /** (名称, 百分比, 详情) */
    interface ProgressFn {
        void accept(String name, double pct, String detail);
    }
}
