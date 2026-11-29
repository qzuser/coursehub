package platform

import (
	"fmt"
	"strings"

	"coursehub/internal/core"
)

// ScanHomework 作业类课件扫描：作业/测验混在课件列表里，只能列状态不能作答。
// 按 file_type 识别作业类，进度达标（done 或 speed>=100）记为 state=4，否则 1。
func (s *Icve) ScanHomework() []core.HomeworkItem {
	if err := s.login(); err != nil {
		return nil
	}
	rows, err := s.courses(false)
	if err != nil {
		return nil
	}

	// 作业类 fileType（与 Python 的 WORK_TYPES / SKIP_TYPES 一致）。
	workTypes := map[string]bool{}
	for _, t := range []string{"作业", "测验", "考试", "讨论", "课堂活动", "签到", "homework", "exam", "quiz", "topic", "discussion"} {
		workTypes[strings.ToLower(t)] = true
	}

	out := make([]core.HomeworkItem, 0)
	for ci, row := range rows {
		infoId := ""
		if row.Extra != nil {
			infoId = row.Extra["infoId"]
		}
		if infoId == "" {
			infoId = row.Key
		}
		cells, err := s.collectCells(row.Key, infoId)
		if err != nil {
			continue
		}
		for _, c := range cells {
			if !workTypes[strings.ToLower(strings.TrimSpace(c.fileType))] {
				continue
			}
			state := "1"
			if c.done || c.speed >= 100 {
				state = "4"
			}
			out = append(out, core.HomeworkItem{
				Platform:    "icve",
				Course:      row.Name,
				Name:        c.name,
				State:       state,
				Key:         c.sourceId,
				CourseIndex: ci + 1,
				Extra: map[string]string{
					"infoId":   infoId,
					"courseId": row.Key,
					"fileType": c.fileType,
					"score":    fmt.Sprintf("%.0f%%", c.speed),
				},
			})
		}
	}
	return out
}
