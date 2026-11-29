package platform

import (
	"encoding/json"
	"fmt"
	"math"
	"time"

	"coursehub/internal/core"
)

// beat 上报一次学习记录（明文 JSON，aiHeaders）。失败返回 false。
func (s *Icve) beat(c cell, pos float64) bool {
	rec := studyRecord{
		ActualNum:        pos,
		LastNum:          pos,
		ResourceTotalNum: c.total,
		TotalNum:         c.total,
		StudyDuration:    c.total,
		Speed:            100.0,
		CourseID:         c.courseId,
		CourseInfoID:     c.infoId,
		SourceID:         c.sourceId,
		ID:               randomUUID(),
	}
	body, _ := json.Marshal(rec)
	r, err := s.http.PostJSON(AI+"/course/studyRecord", string(body), s.aiHeaders())
	if err != nil {
		return false
	}
	return core.JNum(core.JObj(core.Parse(r.Body)), "code", -1) == 200
}

// Brush 刷课：逐课取未完成的课件，分段上报学习记录。
// 图片类课件只报一次；视频按每 5 秒一段上报，失败重试一次。
func (s *Icve) Brush(rows []core.CourseRow, cb func(string, float64, string)) error {
	if err := s.login(); err != nil {
		return err
	}
	totalCells, doneCells := 0, 0
	for _, row := range rows {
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
		pending := make([]cell, 0)
		for _, c := range cells {
			if !c.done {
				pending = append(pending, c)
			}
		}
		if cb != nil {
			cb(row.Name, 0, fmt.Sprintf("待刷 %d 个课件", len(pending)))
		}

		ci := 0
		for _, c := range pending {
			ci++
			totalCells++
			n := 1
			if !c.image {
				n = int(math.Ceil(c.total / 5.0))
			}
			for i := 1; i <= n; i++ {
				pos := c.total
				if i != n {
					pos = math.Min(c.total, float64(i)*5.0)
				}
				if !s.beat(c, pos) {
					time.Sleep(1500 * time.Millisecond)
					s.beat(c, pos) // 失败重试一次
				}
				if i%2 == 0 || i == n {
					time.Sleep(120 * time.Millisecond)
				}
			}
			doneCells++
			if cb != nil {
				pct := float64(ci) * 100.0 / float64(max(1, len(pending)))
				cb(row.Name, pct, fmt.Sprintf("课件 %d/%d", ci, len(pending)))
			}
		}
	}
	if cb != nil {
		cb("完成", 100, fmt.Sprintf("职教刷课结束 %d/%d", doneCells, totalCells))
	}
	return nil
}
