package platform

import (
	"fmt"
	"net/url"
	"strconv"
	"time"

	"coursehub/internal/core"
)

// polymas 通用 POST（明文 JSON + uuid + 全量 cookie）。
func (s *Zhs) polymasPost(path, body string) (map[string]interface{}, error) {
	h := map[string]string{
		"Content-Type": "application/json;charset=UTF-8",
		"Origin":       "https://hike-teaching-center.polymas.com",
		"Referer":      "https://hike-teaching-center.polymas.com/",
		"uuid":         s.parseUUID(),
	}
	r, err := s.http.PostJSON(polymasHost+path, body, h)
	if err != nil {
		return nil, err
	}
	o := core.JObj(core.Parse(r.Body))
	if o["success"] != true {
		return nil, fmt.Errorf("polymas code=%d %s", core.JNum(o, "code", -1), core.JStr(o, "msg"))
	}
	return o, nil
}

// polymas 通用 GET（term/list 和 library_folder 都是 GET，坑：Java 已修）。
func (s *Zhs) polymasGet(path string) (map[string]interface{}, error) {
	h := map[string]string{
		"Origin":  "https://hike-teaching-center.polymas.com",
		"Referer": "https://hike-teaching-center.polymas.com/",
		"uuid":    s.parseUUID(),
	}
	r, err := s.http.Get(polymasHost+path, h)
	if err != nil {
		return nil, err
	}
	o := core.JObj(core.Parse(r.Body))
	if o["success"] != true {
		return nil, fmt.Errorf("polymas code=%d %s", core.JNum(o, "code", -1), core.JStr(o, "msg"))
	}
	return o, nil
}

func (s *Zhs) polymasTermOf(cid string) (int, error) {
	o, err := s.polymasGet("/student-course/student/term/list")
	if err != nil {
		return 0, err
	}
	data := core.JArr(o["data"])
	for _, r := range data {
		m := core.JObj(r)
		if m["isCurrent"] == true {
			return core.JNum(m, "term", 0), nil
		}
	}
	if len(data) == 0 {
		return 0, nil
	}
	return core.JNum(core.JObj(data[0]), "term", 0), nil
}

func (s *Zhs) polymasClassOf(cid string, term int) (string, error) {
	o, err := s.polymasPost("/student-course/student/classList",
		fmt.Sprintf(`{"courseId":"%s","term":%d}`, jq(cid), term))
	if err != nil {
		return "", err
	}
	arr := core.JArr(o["data"])
	if len(arr) == 0 {
		return "", nil
	}
	return core.JStr(core.JObj(arr[0]), "classId"), nil
}

func (s *Zhs) polymasFolder(cid string, term int) (string, error) {
	o, err := s.polymasGet(fmt.Sprintf("/teacher-course/library/course/findStudyLibraryByCourseId?courseId=%s&term=%d", url.QueryEscape(cid), term))
	if err != nil {
		return "", err
	}
	if v, ok := o["data"].(string); ok {
		return v, nil
	}
	return fmt.Sprint(o["data"]), nil
}

// statPolymas: resource_tree 数资源 + 已完成的。
func (s *Zhs) statPolymas(row core.CourseRow) (int, int, error) {
	cid := row.Extra["courseId"]
	term, _ := strconv.Atoi(row.Extra["term"])
	if term == 0 {
		var err error
		term, err = s.polymasTermOf(cid)
		if err != nil {
			return 0, 0, err
		}
	}
	classID := row.Extra["classId"]
	if classID == "" {
		var err error
		classID, err = s.polymasClassOf(cid, term)
		if err != nil {
			return 0, 0, err
		}
	}
	folder, err := s.polymasFolder(cid, term)
	if err != nil {
		return 0, 0, err
	}
	if folder == "" {
		return 0, 0, nil
	}
	tree, err := s.polymasPost("/student-course/study/student/resource/queryTree",
		fmt.Sprintf(`{"libraryFolderId":"%s","classId":"%s","courseId":"%s","term":%d}`, jq(folder), jq(classID), jq(cid), term))
	if err != nil {
		return 0, 0, err
	}
	leaves := []map[string]interface{}{}
	polymasWalk(tree["data"], &leaves)
	done := 0
	for _, n := range leaves {
		if n["isFinished"] == true || core.JNum(n, "completePercentage", 0) >= 100 {
			done++
		}
	}
	return len(leaves), done, nil
}

func polymasWalk(nodes interface{}, out *[]map[string]interface{}) {
	for _, n := range core.JArr(nodes) {
		m := core.JObj(n)
		if core.JNum(m, "type", 0) == 2 {
			*out = append(*out, m)
		}
		polymasWalk(m["children"], out)
	}
}

func (s *Zhs) polymasDetail(cid, folder, rid string, term int) (map[string]interface{}, error) {
	o, err := s.polymasPost("/student-course/study/student/resource/detail",
		fmt.Sprintf(`{"courseId":"%s","libraryFolderId":"%s","resourceId":"%s","term":%d}`, jq(cid), jq(folder), jq(rid), term))
	if err != nil {
		return nil, err
	}
	return core.JObj(o["data"]), nil
}

// polymasReport 每 30 秒一个窗口上报；startDate/endDate 是 Asia/Shanghai 时间。
func (s *Zhs) polymasReport(cid, rid string, start, end int) (map[string]interface{}, error) {
	loc, err := time.LoadLocation("Asia/Shanghai")
	if err != nil {
		loc = time.FixedZone("CST", 8*3600)
	}
	now := time.Now().In(loc)
	f := "2006-01-02 15:04:05"
	body := fmt.Sprintf(`{"startWatchTime":%d,"endWatchTime":%d,"startDate":"%s","endDate":"%s","studyTotalTime":%d,"clientType":"Windows","courseId":"%s","resourceId":"%s"}`,
		start, end,
		now.Add(time.Duration(start)*time.Second).Format(f),
		now.Add(time.Duration(end)*time.Second).Format(f),
		end-start, jq(cid), jq(rid))
	return s.polymasPost("/student-course/study/student/record/report", body)
}

// brushPolymas AI 智课刷课：resource_tree → resource_detail → 每 30 秒窗口 report。
func (s *Zhs) brushPolymas(row core.CourseRow, cb func(string, float64, string)) error {
	cid := row.Extra["courseId"]
	term, _ := strconv.Atoi(row.Extra["term"])
	if term == 0 {
		var err error
		term, err = s.polymasTermOf(cid)
		if err != nil {
			return err
		}
	}
	classID := row.Extra["classId"]
	if classID == "" {
		var err error
		classID, err = s.polymasClassOf(cid, term)
		if err != nil {
			return err
		}
	}
	folder, err := s.polymasFolder(cid, term)
	if err != nil {
		return err
	}
	if folder == "" {
		cb(row.Name, 100, "没有学习资源库")
		return nil
	}
	tree, err := s.polymasPost("/student-course/study/student/resource/queryTree",
		fmt.Sprintf(`{"libraryFolderId":"%s","classId":"%s","courseId":"%s","term":%d}`, jq(folder), jq(classID), jq(cid), term))
	if err != nil {
		return err
	}
	leaves := []map[string]interface{}{}
	polymasWalk(tree["data"], &leaves)
	pending := []map[string]interface{}{}
	for _, n := range leaves {
		if n["isFinished"] != true && core.JNum(n, "completePercentage", 0) < 100 {
			pending = append(pending, n)
		}
	}
	cb(row.Name, 0, fmt.Sprintf("待刷 %d 个资源", len(pending)))
	s.debug("info", fmt.Sprintf("%s：AI 智课 %d 个资源，待刷 %d", row.Name, len(leaves), len(pending)))
	done := 0
	for i, n := range pending {
		rid := core.JStr(n, "id")
		det, err := s.polymasDetail(cid, folder, rid, term)
		if err != nil {
			s.debug("warn", rid+"："+err.Error())
			continue
		}
		total := core.JNum(det, "duration", 0)
		end0 := core.JNum(det, "endWatchTime", 0)
		if total <= 0 {
			total = 600
		}
		start := end0
		if start < 0 {
			start = 0
		}
		for t := start; t < total; t += 30 {
			wEnd := total
			if t+30 < total {
				wEnd = t + 30
			}
			if _, err := s.polymasReport(cid, rid, t, wEnd); err != nil {
				s.debug("warn", rid+" 上报："+err.Error())
			}
			time.Sleep(200 * time.Millisecond)
		}
		done++
		cb(row.Name, float64(i+1)*100/float64(maxInt(1, len(pending))),
			fmt.Sprintf("%s 完成 %d/%d", rid, done, len(pending)))
	}
	cb(row.Name, 100, fmt.Sprintf("AI 智课刷完 %d/%d", done, len(pending)))
	return nil
}

func maxInt(a, b int) int {
	if a > b {
		return a
	}
	return b
}
