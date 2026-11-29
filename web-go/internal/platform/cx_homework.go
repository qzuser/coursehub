package platform

import (
	"strings"

	"coursehub/internal/core"
)

// ---------- 作业扫描 ----------

// ScanHomework 扫描章节里未完成的 workid 任务点。
func (s *Chaoxing) ScanHomework() []core.HomeworkItem {
	out := []core.HomeworkItem{}
	s.reloadCookies()
	rows, err := s.Courses(false)
	if err != nil {
		return out
	}
	for ci, row := range rows {
		info := s.findInfo(row.Key, row.Extra)
		if info == nil {
			continue
		}
		r, err := s.http.Get(studentCourseURL(info.CourseID, info.ClazzID, info.CPI), nil)
		if err != nil {
			continue
		}
		for _, li := range reLiBlock.FindAllString(r.Body, -1) {
			if !reCurID.MatchString(li) || !strings.Contains(li, "knowledgeJobCount") {
				continue
			}
			knowID := checkboxValue(li)
			if knowID == "" {
				continue
			}
			title := pointTitle(li, knowID)
			cr, err := s.http.Get(cardsPageURL(info.ClazzID, info.CourseID, knowID, info.CPI, "0"), nil)
			if err != nil {
				continue
			}
			for _, hw := range pendingWorks(cr.Body) {
				out = append(out, core.HomeworkItem{
					Platform: "chaoxing", Course: row.Name, Name: title + " · " + hw,
					State: "待完成", Key: "cx:" + info.CourseID + ":" + knowID + ":" + hw,
					CourseIndex: ci + 1, Extra: map[string]string{},
				})
			}
		}
	}
	return out
}
