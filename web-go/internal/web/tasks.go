package web

import (
	"fmt"
	"os"
	"path/filepath"
	"strconv"
	"strings"
	"sync"

	"coursehub/internal/core"
)

// iniWriteMu 保证 config.ini 的读-改-原子写串行化。
var iniWriteMu sync.Mutex

// taskStopped 检查任务是否已取消或收到 done 信号。
func taskStopped(t *core.Task) bool {
	if t == nil {
		return false
	}
	select {
	case <-t.Done():
		return true
	default:
		return false
	}
}

func (s *Server) runTask(t *core.Task, action string, d map[string]interface{}, cb func(string, float64, string)) error {
	plat, acc := core.JStr(d, "platform"), core.JStr(d, "account")
	keys := stringKeys(core.JArr(d["keys"]))
	rows := courseRowsFromRequest(plat, d)
	switch action {
	case "brush":
		if s.BrushFn == nil {
			return fmt.Errorf("刷课未实现")
		}
		if len(rows) == 0 {
			if s.CoursesFn == nil {
				return fmt.Errorf("课程读取未实现")
			}
			fresh, err := s.CoursesFn(plat, acc, false)
			if err != nil {
				return err
			}
			rows = fresh
		}
		picked := pickCourses(rows, keys)
		cb("刷课", 0, fmt.Sprintf("%d 门课", len(picked)))
		total := float64(len(picked))
		failed := []string{}
		for i, r := range picked {
			if taskStopped(t) {
				return nil
			}
			var lastDetail string
			detailCB := func(n string, pct float64, det string) {
				if det != "" {
					lastDetail = det
					s.log("dim", n+" "+det)
				}
				// 第 i 门课完成时 (i+1)/total，而不是 i/total（中间课程曾误报 100）。
				// 外层钳制到 [0,100]，避免异常 pct 让回调进度越过 100。
				pctAll := float64(i+1)*100/total + pct/total
				if pctAll < 0 {
					pctAll = 0
				} else if pctAll > 100 {
					pctAll = 100
				}
				cb(n, pctAll, det)
			}
			if err := s.BrushFn(plat, acc, []core.CourseRow{r}, detailCB); err != nil {
				s.log("warn", r.Name+" 刷课失败："+err.Error())
				failed = append(failed, r.Name)
			} else if lastDetail != "" {
				cb(r.Name, 100, lastDetail)
			}
		}
		if len(failed) > 0 {
			return fmt.Errorf("%d 门课刷课失败：%s", len(failed), strings.Join(failed, "、"))
		}
		return nil
	case "doHomework":
		if taskStopped(t) {
			return nil
		}
		if s.DoHomeworkFn == nil {
			return fmt.Errorf("作业未实现")
		}
		return s.DoHomeworkFn(acc, keys, cb, func() bool { return taskStopped(t) })
	}
	return fmt.Errorf("未知动作：%s", action)
}

func stringKeys(values []interface{}) []string {
	keys := []string{}
	for _, k := range values {
		keys = append(keys, core.JStr(map[string]interface{}{"v": k}, "v"))
	}
	return keys
}

// courseRowsFromRequest 从任务请求恢复前端课程行。Extra 包含 zhs rac/courseId、
// chaoxing clazzId/cpi 等刷课必需字段；缺失时由后端重新列课兜底。
func courseRowsFromRequest(plat string, d map[string]interface{}) []core.CourseRow {
	out := []core.CourseRow{}
	for _, item := range core.JArr(d["courses"]) {
		m := core.JObj(item)
		extra := map[string]string{}
		for k, v := range core.JObj(m["extra"]) {
			extra[k] = core.JStr(map[string]interface{}{"v": v}, "v")
		}
		out = append(out, core.CourseRow{
			Platform: core.JStrDef(m, "platform", plat),
			Key:      core.JStr(m, "key"),
			Name:     core.JStr(m, "name"),
			Status:   core.JStr(m, "status"),
			Total:    core.JNum(m, "total", 0),
			Done:     core.JNum(m, "done", 0),
			Extra:    extra,
		})
	}
	return out
}

func pickCourses(rows []core.CourseRow, keys []string) []core.CourseRow {
	out := []core.CourseRow{}
	for _, r := range rows {
		if len(keys) == 0 || contains(keys, r.Key) {
			out = append(out, r)
		}
	}
	return out
}

func contains(list []string, v string) bool {
	for _, x := range list {
		if x == v {
			return true
		}
	}
	return false
}

func (s *Server) accountList() []map[string]interface{} {
	out := []map[string]interface{}{}
	for _, p := range s.profiles.List() {
		st := s.profiles.VerifiedLoginStatus(p[0])
		out = append(out, core.M("slug", p[0], "name", p[1], "created", p[2], "current", p[3] == "1",
			"zhs", st.Zhs, "icve", st.Icve, "chaoxing", st.Chaoxing))
	}
	return out
}

func (s *Server) verifyAccounts(slug string) []map[string]interface{} {
	if s.VerifyFn == nil {
		return []map[string]interface{}{}
	}
	items := s.VerifyFn()
	if slug != "" {
		if !core.ValidSlug(slug) {
			return []map[string]interface{}{}
		}
		filtered := make([]map[string]interface{}, 0, len(items))
		for _, item := range items {
			if core.JStr(item, "slug") == slug {
				filtered = append(filtered, item)
			}
		}
		items = filtered
	}
	statuses := map[string]core.LoginStatus{}
	for _, item := range items {
		slug := core.JStr(item, "slug")
		if slug == "" || !core.ValidSlug(slug) {
			continue
		}
		statuses[slug] = core.LoginStatus{
			Zhs:      stateIsValid(core.JStr(item, "zhs")),
			Icve:     stateIsValid(core.JStr(item, "icve")),
			Chaoxing: stateIsValid(core.JStr(item, "chaoxing")),
		}
	}
	for slug, st := range statuses {
		s.profiles.SetVerifiedLoginStatus(slug, st)
	}
	return items
}

func stateIsValid(v string) bool { return v == "VALID" }

func (s *Server) saveSettings(d map[string]interface{}) map[string]interface{} {
	slug := core.JStr(d, "account")
	if slug == "" {
		slug = s.profiles.Current()
	}
	if !core.ValidSlug(slug) {
		return core.M("ok", false, "message", "无效的档案名")
	}
	dir := filepath.Join(s.Root(), "profiles", slug)
	if err := os.MkdirAll(dir, 0755); err != nil {
		return core.M("ok", false, "message", err.Error())
	}
	path := filepath.Join(dir, "config.ini")

	iniWriteMu.Lock()
	defer iniWriteMu.Unlock()
	body, err := os.ReadFile(path)
	if err != nil {
		body = []byte("[homework]\nrequire_all = true\n\n[question_bank]\nenabled = true\n\n[plats]\nzhs_jobs = 1\nzhs_speed = 4\nchaoxing_jobs = 4\n")
	}
	text := string(body)
	setIni := func(section, key, value string) {
		text = setIniValue(text, section, key, value)
	}
	setIni("homework", "require_all", strconv.FormatBool(core.JBool(d["require_all"])))
	setIni("question_bank", "enabled", strconv.FormatBool(core.JBool(d["tiku_enabled"])))
	jobs := clampInt(int(core.JNum(d, "zhs_jobs", 1)), 1, 1)
	speed := clampInt(int(core.JNum(d, "zhs_speed", 4)), 1, 100)
	cxJobs := clampInt(int(core.JNum(d, "chaoxing_jobs", 4)), 4, 8)
	setIni("plats", "zhs_jobs", strconv.Itoa(jobs))
	setIni("plats", "zhs_speed", strconv.Itoa(speed))
	setIni("plats", "chaoxing_jobs", strconv.Itoa(cxJobs))
	if err := writeFileAtomic(path, []byte(text), 0644); err != nil {
		return core.M("ok", false, "message", err.Error())
	}
	return core.M("ok", true)
}

// writeFileAtomic 同目录临时文件 + Rename，避免写入中断留下半个 ini。
func writeFileAtomic(path string, data []byte, perm os.FileMode) error {
	tmp, err := os.CreateTemp(filepath.Dir(path), ".config-*.tmp")
	if err != nil {
		return err
	}
	tmpPath := tmp.Name()
	defer os.Remove(tmpPath)
	if _, err := tmp.Write(data); err != nil {
		tmp.Close()
		return err
	}
	if err := tmp.Chmod(perm); err != nil {
		tmp.Close()
		return err
	}
	if err := tmp.Close(); err != nil {
		return err
	}
	return os.Rename(tmpPath, path)
}

// setIniValue 大小写不敏感匹配 section/key，并保留原有 key 文本；新增 key 时插入
// 已有 section 内（下一个 [header] 之前），而不是在文件末尾另起一个同名 section。
func setIniValue(text, section, key, value string) string {
	lines := strings.Split(text, "\n")
	type header struct {
		name string
		idx  int
	}
	headers := []header{}
	for i, line := range lines {
		t := strings.TrimSpace(line)
		if strings.HasPrefix(t, "[") && strings.HasSuffix(t, "]") {
			headers = append(headers, header{strings.TrimSpace(t[1 : len(t)-1]), i})
		}
	}
	secIdx := -1
	for i, h := range headers {
		if strings.EqualFold(h.name, section) {
			secIdx = i
			break
		}
	}
	if secIdx < 0 {
		if len(lines) > 0 && lines[len(lines)-1] != "" {
			lines = append(lines, "")
		}
		lines = append(lines, "["+section+"]", key+" = "+value, "")
		return strings.Join(lines, "\n")
	}
	start := headers[secIdx].idx + 1
	end := len(lines)
	if secIdx+1 < len(headers) {
		end = headers[secIdx+1].idx
	}
	for i := start; i < end; i++ {
		line := lines[i]
		if !strings.Contains(line, "=") {
			continue
		}
		parts := strings.SplitN(line, "=", 2)
		if strings.EqualFold(strings.TrimSpace(parts[0]), key) {
			// 保留原 key 文本，只替换值。
			lines[i] = strings.TrimSpace(parts[0]) + " = " + value
			return strings.Join(lines, "\n")
		}
	}
	// key 不存在：插入 section 末尾（下一个 header 之前）。
	insertAt := end
	for insertAt > start && strings.TrimSpace(lines[insertAt-1]) == "" {
		insertAt--
	}
	lines = append(lines[:insertAt], append([]string{key + " = " + value}, lines[insertAt:]...)...)
	return strings.Join(lines, "\n")
}

func clampInt(v, min, max int) int {
	if v < min {
		return min
	}
	if v > max {
		return max
	}
	return v
}

func courseMaps(rows []core.CourseRow) []map[string]interface{} {
	out := []map[string]interface{}{}
	for _, r := range rows {
		out = append(out, core.M("platform", r.Platform, "key", r.Key, "name", r.Name,
			"total", r.Total, "done", r.Done, "pct", r.Pct(), "status", r.Status,
			"brushable", r.Brushable(), "platform_name", platName(r.Platform),
			"extra", r.Extra))
	}
	return out
}

func platName(p string) string {
	switch p {
	case "zhs":
		return "智慧树"
	case "icve":
		return "智慧职教"
	case "chaoxing":
		return "学习通"
	}
	return p
}
