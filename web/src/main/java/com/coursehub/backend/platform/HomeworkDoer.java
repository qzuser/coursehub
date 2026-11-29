package com.coursehub.backend.platform;

import com.coursehub.backend.core.Backend;
import com.coursehub.backend.core.PlatformService;
import java.util.List;

/** 可选接口：平台能"做作业"就实现它。 */
public interface HomeworkDoer {
    /** 扫描可用于做题的作业项（带完整 ID）。 */
    List<Backend.HomeworkItem> scanForDo();
    /** 做一份作业。 */
    void doOne(Backend.HomeworkItem hw, PlatformService.ProgressFn cb, int idx, int total);
}
