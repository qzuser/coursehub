package com.coursehub.backend.core;

import java.util.List;

/** 可选接口：平台若能扫作业就实现它。 */
public interface HomeworkScanner {
    List<Backend.HomeworkItem> scanHomework();
}
