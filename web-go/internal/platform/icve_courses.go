package platform

import (
	"fmt"
	"strings"

	"coursehub/internal/core"
)

// Courses 列课程（myCourse + myLearn 去重）。deep=true 时逐课统计课件完成情况。
func (s *Icve) Courses(deep bool) ([]core.CourseRow, error) {
	if err := s.login(); err != nil {
		return nil, err
	}
	return s.courses(deep)
}

// courses 不含登录的内部列课逻辑，供 ScanHomework 复用避免重复换票。
func (s *Icve) courses(deep bool) ([]core.CourseRow, error) {
	rows := make([]core.CourseRow, 0)
	seen := map[string]bool{}
	for _, endpoint := range []string{"myCourse", "myLearn"} {
		u := fmt.Sprintf("%s/mooc/%s?pageNum=1&pageSize=100", PORTAL, endpoint)
		r, err := s.http.Get(u, s.portalHeaders())
		if err != nil {
			continue
		}
		for _, item := range rowsOf(core.Parse(r.Body)) {
			c := core.JObj(item)
			cid := core.JStr(c, "courseId")
			if cid == "" {
				cid = core.JStr(c, "id")
			}
			infoId := core.JStr(c, "courseInfoId")
			name := core.JStr(c, "courseName")
			if name == "" {
				name = core.JStr(c, "openCourseName")
			}
			if name == "" {
				name = core.JStr(c, "courseInfoName")
			}
			if cid == "" || seen[cid] {
				continue
			}
			seen[cid] = true

			total, done, status := 0, 0, "待统计"
			if deep {
				t, d, err := s.cellStat(cid, infoId)
				if err != nil {
					status = "统计失败：" + err.Error()
				} else {
					total, done = t, d
					switch {
					case total > 0 && done >= total:
						status = "已完成"
					case total > 0:
						status = fmt.Sprintf("待刷 %d", total-done)
					default:
						status = ""
					}
				}
			}
			rows = append(rows, core.CourseRow{
				Platform: "icve",
				Key:      cid,
				Name:     name,
				Total:    total,
				Done:     done,
				Status:   status,
				Extra:    map[string]string{"infoId": infoId},
			})
		}
	}
	return rows, nil
}

// cellStat 统计某门课课件总数与已完成数（对应 Java cellStat）。
func (s *Icve) cellStat(courseId, infoId string) (int, int, error) {
	base := AI + "/course/studyRecord/"
	doneR, err := s.http.Get(base+"completed/courseware?courseInfoId="+enc(infoId)+"&courseId="+enc(courseId), s.aiHeaders())
	if err != nil {
		return 0, 0, err
	}
	doneSet := map[string]bool{}
	for _, id := range rowsOf(core.Parse(doneR.Body)) {
		doneSet[sval(id)] = true
	}

	cellR, err := s.http.Get(base+"getCellStudyList?courseInfoId="+enc(infoId)+"&courseId="+enc(courseId)+"&pageNum=1&pageSize=500", s.aiHeaders())
	if err != nil {
		return 0, 0, err
	}
	cells := rowsOf(core.Parse(cellR.Body))
	done := 0
	for _, item := range cells {
		c := core.JObj(item)
		sid := core.JStr(c, "sourceId")
		if sid == "" {
			sid = core.JStr(c, "nodeId")
		}
		if doneSet[sid] {
			done++
		}
	}
	return len(cells), done, nil
}

// collectCells 列出某门课所有课件 + 已完成集合（对应 Java collectCells）。
func (s *Icve) collectCells(courseId, infoId string) ([]cell, error) {
	base := AI + "/course/studyRecord/"
	doneR, err := s.http.Get(base+"completed/courseware?courseInfoId="+enc(infoId)+"&courseId="+enc(courseId), s.aiHeaders())
	if err != nil {
		return nil, err
	}
	doneSet := map[string]bool{}
	for _, id := range rowsOf(core.Parse(doneR.Body)) {
		doneSet[sval(id)] = true
	}

	cellR, err := s.http.Get(base+"getCellStudyList?courseInfoId="+enc(infoId)+"&courseId="+enc(courseId)+"&pageNum=1&pageSize=500", s.aiHeaders())
	if err != nil {
		return nil, err
	}
	out := make([]cell, 0)
	for _, item := range rowsOf(core.Parse(cellR.Body)) {
		c := core.JObj(item)
		sid := core.JStr(c, "sourceId")
		if sid == "" {
			sid = core.JStr(c, "nodeId")
		}
		if sid == "" {
			continue
		}
		sec := float64(core.JNum(c, "videoTime", 0))
		ft := core.JStr(c, "fileType")
		if ft == "" {
			ft = core.JStr(c, "file_type")
		}
		nm := core.JStr(c, "name")
		if nm == "" {
			nm = core.JStr(c, "fileName")
		}
		if nm == "" {
			nm = core.JStr(c, "cellName")
		}
		spd := float64(core.JNum(c, "speed", 0))
		if spd == 0 {
			spd = float64(core.JNum(c, "studySpeed", 0))
		}
		if spd == 0 {
			spd = float64(core.JNum(c, "completeRate", 0))
		}
		if spd == 0 {
			spd = float64(core.JNum(c, "progress", 0))
		}
		isImage := strings.EqualFold(ft, "image")
		if sec <= 0 {
			sec = 600 // 无时长兜底 10 分钟
		}
		out = append(out, cell{
			sourceId: sid, courseId: courseId, infoId: infoId,
			fileType: ft, name: nm, total: sec, speed: spd,
			done: doneSet[sid], image: isImage,
		})
	}
	return out, nil
}
