package core

// Platform 平台服务统一接口。
type Platform interface {
    Courses(deep bool) ([]CourseRow, error)
    Brush(rows []CourseRow, cb func(string, float64, string)) error
    ScanHomework() []HomeworkItem
}

// BrushProfile 分平台并发/倍速（对齐 Java BrushProfile）。
type BrushProfile struct {
    Jobs  int
    Speed float64
}

func ProfileFor(platform string) BrushProfile {
    switch platform {
    case "zhs":    return BrushProfile{1, 4.0}
    case "icve":   return BrushProfile{3, 1.0}
    case "chaoxing": return BrushProfile{4, 1.0}
    }
    return BrushProfile{2, 1.0}
}
