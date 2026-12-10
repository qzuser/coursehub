package platform

import (
	"errors"
	"fmt"
	"io"
	"net/http"
	"net/url"
	"os"
	"path/filepath"
	"regexp"
	"sort"
	"strings"
	"sync"
	"time"

	"coursehub/internal/core"
)

// examSso 作业域 CAS SSO：passport/cas/login?service= → 302 ticket → 跟随种 SESSION。
func (s *Zhs) examSso() error {
	if s.ssoDone {
		return nil
	}
	s.reloadCookies()
	serviceURL := zhsHOMEWORK + "/studentExam/gateway/t/v1/student/getStudentHomework"
	r, err := s.http.GetNoRedirect(zhsPASSPORT + "/cas/login?service=" + serviceURL)
	if err != nil {
		return err
	}
	loc := s.http.Location(r)
	if r.Status == 302 && strings.Contains(loc, "ticket=") {
		if _, err := s.http.Get(loc, nil); err != nil {
			return err
		}
		s.ssoDone = true
		s.debug("ok", "作业域 CAS 认证通过")
		return nil
	}
	return fmt.Errorf("作业域 CAS 认证失败（CASTGC 过期，需重新扫码登录）")
}

// VerifyLogin 登录态探测：CASTGC 换票判断 → VALID/EXPIRED/NONE。
func (s *Zhs) VerifyLogin() string {
	s.reloadCookies()
	if len(s.http.Cookies()) == 0 {
		return "NONE"
	}
	serviceURL := zhsHOMEWORK + "/studentExam/gateway/t/v1/student/getStudentHomework"
	examOK := false
	if r, err := s.http.GetNoRedirect(zhsPASSPORT + "/cas/login?service=" + serviceURL); err == nil {
		examOK = r.Status == 302 && strings.Contains(s.http.Location(r), "ticket=")
	}
	s.debug("dim", fmt.Sprintf("verifyLogin examOk=%v cookies=%d", examOK, len(s.http.Cookies())))
	if examOK {
		return "VALID"
	}
	if len(s.http.Cookies()) > 0 {
		return "EXPIRED"
	}
	return "NONE"
}

// homeworkQuery exam_key 加密查询（无 dateFormate），检查 status=="200"。
func (s *Zhs) homeworkQuery(recruitID, courseID string, flag int) []map[string]interface{} {
	payload := fmt.Sprintf(`{"recruitId": "%s", "courseId": %s, "flag": %d, "pageSize": 50, "pageNum": 0}`,
		recruitID, numOrZero(courseID), flag)
	body, err := s.encryptedQuery(payload, s.examCipher)
	if err != nil {
		return nil
	}
	r, err := s.http.PostForm(zhsHOMEWORK+"/studentExam/gateway/t/v1/student/getStudentHomework", body, zhsHeaders)
	if err != nil {
		s.debug("warn", "作业查询失败："+err.Error())
		return nil
	}
	o := core.JObj(core.Parse(r.Body))
	if status := core.JStr(o, "status"); status != "200" {
		s.debug("warn", "作业查询 status="+status+" "+core.JStr(o, "message"))
		return nil
	}
	out := []map[string]interface{}{}
	for _, item := range core.JArr(core.JObj(o["rt"])["studentHomeworkList"]) {
		out = append(out, core.JObj(item))
	}
	return out
}

// ScanHomework 扫描作业：CAS SSO → 每门知到课扫 flag=1/2。
func (s *Zhs) ScanHomework() []core.HomeworkItem {
	out := []core.HomeworkItem{}
	if err := s.examSso(); err != nil {
		s.debug("err", "智慧树作业扫描失败："+err.Error())
		return out
	}
	courses, err := s.listZhidao()
	if err != nil {
		s.debug("err", "智慧树作业扫描失败："+err.Error())
		return out
	}
	for ci, c := range courses {
		recruitID, courseID := c.Extra["recruitId"], c.Extra["courseId"]
		if recruitID == "" || courseID == "" {
			continue
		}
		items := append(s.homeworkQuery(recruitID, courseID, 1), s.homeworkQuery(recruitID, courseID, 2)...)
		for _, h := range items {
			name := core.JStr(h, "examName")
			if name == "" {
				name = core.JStr(h, "name")
			}
			state := core.JNum(h, "state", 1)
			label := "state=" + strconvItoa(state)
			switch state {
			case 1:
				label = "未提交"
			case 4:
				label = "已提交"
			case 5:
				label = "已重置"
			}
			score, total := core.JStr(h, "score"), core.JStr(h, "totalScore")
			if score == "" {
				score = "—"
			}
			if total == "" {
				total = "?"
			}
			id := core.JStr(h, "id")
			if id == "" {
				id = core.JStr(h, "examId")
			}
			examID := core.JStr(h, "examId")
			if examID == "" {
				examID = id
			}
			rID := recruitID
			if rID == "" || rID == "0" {
				rID = strconvItoa(core.JNum(h, "recruitId", 0))
			}
			extra := map[string]string{"examId": examID, "stuExamId": id, "recruitId": rID,
				"courseId": courseID, "totalScore": total}
			out = append(out, core.HomeworkItem{
				Platform: "zhs", Course: c.Name, Name: name + " " + score + "/" + total,
				State: label, CourseIndex: ci + 1, Key: "zhs:" + courseID + ":" + id, Extra: extra,
			})
		}
	}
	return out
}

func strconvItoa(n int) string { return fmt.Sprintf("%d", n) }

// examPost 通用作业请求：exam_key 加密 form，校验 status=="200"，失败重试 1 次。
func (s *Zhs) examPost(path, payload string) (map[string]interface{}, error) {
	var last error
	for attempt := 0; attempt < 2; attempt++ {
		body, err := s.encryptedQuery(payload, s.examCipher)
		if err != nil {
			return nil, err
		}
		r, err := s.http.PostForm(zhsHOMEWORK+path, body, zhsHeaders)
		if err == nil {
			o := core.JObj(core.Parse(r.Body))
			status := core.JStr(o, "status")
			if status == "200" {
				return core.JObj(o["rt"]), nil
			}
			err = fmt.Errorf("作业接口 status=%s %s", status, core.JStr(o, "message"))
		}
		last = err
		if attempt == 0 {
			time.Sleep(1500 * time.Millisecond)
		}
	}
	return nil, last
}

// BankQuery enncy API + 本地缓存（question-bank.json）。查过不重复扣次数。
// stateDir 留空则用当前目录 shared/。
func BankQuery(title string, qtype int, token string) string {
	return bankQuery(title, qtype, token, "", "")
}

// bankQueryFunc 可被测试替换，避免真实网络请求。
var bankQueryFunc = queryBankAPI

// bankStore 进程级题库缓存：按 stateDir 分组，避免每次查询全量读写文件。
// inflight 按 key 去重并发查询，同一题目只扣一次额度。
var bankStore = struct {
	sync.Mutex
	banks    map[string]*questionBank
	inflight map[string]chan string
}{banks: map[string]*questionBank{}, inflight: map[string]chan string{}}

// bankQuery 是 BankQuery 的可指定缓存目录版本（供 DoHomework 用档案 state 目录）。
// stateDir 为本档案 state 绝对路径，root 为数据根，用于共享题库缓存路径。
func bankQuery(title string, qtype int, token, stateDir, root string) string {
	if strings.TrimSpace(title) == "" {
		return ""
	}
	key := fmt.Sprintf("%d|%s", qtype, title)

	cacheKey := stateDir + "\x00" + root
	bankStore.Lock()
	bank := bankStore.banks[cacheKey]
	if bank == nil {
		bank = &questionBank{stateDir: stateDir, root: root, cache: map[string]string{}}
		bank.load()
		bankStore.banks[cacheKey] = bank
	}
	if v, ok := bank.cache[key]; ok {
		bankStore.Unlock()
		return v
	}
	// per-key singleflight：同一题目并发查询只发一次付费请求。
	flightKey := cacheKey + "\x00" + key
	if ch, ok := bankStore.inflight[flightKey]; ok {
		bankStore.Unlock()
		return <-ch
	}
	ch := make(chan string, 1)
	bankStore.inflight[flightKey] = ch
	bankStore.Unlock()

	ans := bankQueryFunc(title, qtype, token)

	bankStore.Lock()
	// 只有查到答案才缓存并持久化；空结果（网络失败/接口异常）不落盘，
	// 避免一次抖动让题目永久失去答案。用快照写盘，避免持锁做磁盘 I/O。
	if ans != "" {
		bank.cache[key] = ans
		snapshot := make(map[string]string, len(bank.cache))
		for k, v := range bank.cache {
			snapshot[k] = v
		}
		delete(bankStore.inflight, flightKey)
		ch <- ans
		close(ch)
		bankStore.Unlock()
		bank.save(snapshot) // 不在全局锁内做磁盘 I/O
	} else {
		// 瞬时失败也放行等待者重试；不写缓存、不落盘。
		delete(bankStore.inflight, flightKey)
		ch <- ans
		close(ch)
		bankStore.Unlock()
	}
	return ans
}

type questionBank struct {
	cache    map[string]string
	stateDir string
	root     string
}

var bankTypes = map[int]string{1: "single", 2: "multiple", 3: "completion", 14: "judgement"}

func (b *questionBank) paths() []string {
	paths := []string{}
	if b.stateDir != "" {
		paths = append(paths, filepath.Join(b.stateDir, "question-bank.json"))
	}
	// 共享缓存：环境变量 CH_SHARED_CACHE > 数据根/shared/
	if env := os.Getenv("CH_SHARED_CACHE"); env != "" {
		paths = append(paths, filepath.Join(env, "question-bank.json"))
	} else if b.root != "" {
		paths = append(paths, filepath.Join(b.root, "shared", "question-bank.json"))
	}
	return paths
}

func (b *questionBank) load() {
	b.cache = map[string]string{}
	for _, path := range b.paths() {
		raw, err := os.ReadFile(path)
		if err != nil {
			continue
		}
		for k, v := range core.JObj(core.Parse(string(raw))) {
			if _, ok := b.cache[k]; !ok {
				b.cache[k] = fmt.Sprint(v)
			}
		}
	}
}

func (b *questionBank) save(cache map[string]string) {
	body := core.Dump(cache)
	for _, path := range b.paths() {
		_ = os.MkdirAll(filepath.Dir(path), 0755)
		_ = os.WriteFile(path, []byte(body), 0644)
	}
}

func queryBankAPI(title string, qtype int, token string) string {
	t := title
	if len(t) > 400 {
		t = t[:400]
	}
	u := fmt.Sprintf("https://tk.enncy.cn/query?title=%s&token=%s&type=%s",
		url.QueryEscape(t), url.QueryEscape(token), bankTypes[qtype])
	client := &http.Client{Timeout: 20 * time.Second}
	req, err := http.NewRequest("GET", u, nil)
	if err != nil {
		return ""
	}
	req.Header.Set("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36")
	resp, err := client.Do(req)
	if err != nil {
		return ""
	}
	defer resp.Body.Close()
	raw, _ := io.ReadAll(io.LimitReader(resp.Body, 1<<20))
	o := core.JObj(core.Parse(string(raw)))
	if core.JNum(o, "code", 0) != 1 {
		return ""
	}
	d := core.JObj(o["data"])
	ans := core.JStr(d, "answer")
	if ans == "" {
		ans = core.JStr(d, "ai")
	}
	return ans
}

var htmlTagRe = regexp.MustCompile(`<[^>]+>`)
var splitRe = regexp.MustCompile(`[#\n\r;；,，、|]+`)
var normRe = regexp.MustCompile(`[\s。.，,；;：:]+`)

func bankNorm(s string) string {
	return strings.ToLower(normRe.ReplaceAllString(htmlTagRe.ReplaceAllString(s, ""), ""))
}

// BankToAnswer 把题库原始答案映射到选项 ID：填空返回原文，其余返回逗号分隔 ID。
func BankToAnswer(raw string, qtype int, optIDs, optTexts []string) string {
	raw = strings.TrimSpace(raw)
	if raw == "" {
		return ""
	}
	if qtype == 3 {
		return strings.TrimSpace(raw)
	}
	selected := []string{}
	seen := map[string]bool{}
	add := func(v string) {
		if !seen[v] {
			seen[v] = true
			selected = append(selected, v)
		}
	}
	for _, part := range splitRe.Split(raw, -1) {
		p := strings.TrimSpace(part)
		if p == "" {
			continue
		}
		matched := false
		for _, id := range optIDs {
			if strings.EqualFold(p, id) {
				add(id)
				matched = true
				break
			}
		}
		if matched {
			continue
		}
		if len(p) == 1 && p[0] >= 'A' && p[0] <= 'Z' {
			idx := int(p[0] - 'A')
			if idx < len(optIDs) {
				add(optIDs[idx])
				continue
			}
		}
		np := bankNorm(p)
		for i, t := range optTexts {
			nt := bankNorm(t)
			if nt != "" && (nt == np || strings.Contains(nt, np) || strings.Contains(np, nt)) {
				add(optIDs[i])
				break
			}
		}
	}
	sort.Strings(selected)
	return strings.Join(selected, ",")
}

// stopOrDefault 把可选的取消钩子规整为恒 false 的空操作，兼容不传钩子的其他调用方。
func stopOrDefault(stop []func() bool) func() bool {
	if len(stop) > 0 && stop[0] != nil {
		return stop[0]
	}
	return func() bool { return false }
}

// DoHomework 作业提交：examSso → doHomework → 题库查答案 → saveStudentAnswer → submit。
func (s *Zhs) DoHomework(keys []string, cb func(string, float64, string), stop ...func() bool) error {
	cancelled := stopOrDefault(stop)
	if cancelled() {
		return nil
	}
	failures := []error{}
	if err := s.examSso(); err != nil {
		for _, k := range keys {
			cb(k, 100, "作业域认证失败："+err.Error())
			failures = append(failures, fmt.Errorf("%s 作业域认证：%w", k, err))
		}
		return errors.Join(failures...)
	}
	all := s.ScanHomework()
	wanted := map[string]bool{}
	for _, k := range keys {
		wanted[k] = true
	}
	idx, total := 0, len(keys)
	for _, hw := range all {
		if cancelled() {
			break
		}
		if !wanted[hw.Key] {
			continue
		}
		idx++
		if err := s.doOneHomework(hw, cb, idx, maxInt(1, total), cancelled); err != nil {
			failures = append(failures, fmt.Errorf("%s：%w", hw.Name, err))
		}
	}
	if !cancelled() {
		for _, k := range keys {
			found := false
			for _, hw := range all {
				if hw.Key == k {
					found = true
					break
				}
			}
			if !found {
				cb(k, 100, "未找到作业")
				failures = append(failures, fmt.Errorf("%s 未找到作业", k))
			}
		}
	}
	return errors.Join(failures...)
}

// doOneHomework 做一份作业。
func (s *Zhs) doOneHomework(hw core.HomeworkItem, cb func(string, float64, string), idx, total int, stop ...func() bool) error {
	cancelled := stopOrDefault(stop)
	sid, examID := hw.Extra["stuExamId"], hw.Extra["examId"]
	recruitID, courseID := hw.Extra["recruitId"], hw.Extra["courseId"]
	if sid == "" || examID == "" || recruitID == "" {
		cb(hw.Name, 100, "缺少作业ID，跳过")
		return errors.New("缺少作业ID")
	}
	doPayload := fmt.Sprintf(`{"recruitId": "%s", "examId": "%s", "studentExamId": "%s", "schoolId": "625", "courseId": %s}`,
		recruitID, examID, sid, numOrZero(courseID))
	rt, err := s.examPost("/studentExam/gateway/t/v1/student/doHomework", doPayload)
	if err != nil {
		cb(hw.Name, 100, "失败："+err.Error())
		return err
	}
	base := core.JObj(rt["examBase"])
	questions := []map[string]interface{}{}
	for _, part := range core.JArr(base["workExamParts"]) {
		for _, q := range core.JArr(core.JObj(part)["questionDtos"]) {
			questions = append(questions, core.JObj(q))
		}
	}
	if len(questions) == 0 {
		cb(hw.Name, 100, "试卷没有题目")
		return errors.New("试卷没有题目")
	}
	type answer struct {
		eid, ans string
		qtype    int
	}
	answers := []answer{}
	missing := 0
	for _, q := range questions {
		if cancelled() {
			return nil
		}
		eid := core.JStr(q, "eid")
		qtype := core.JNum(core.JObj(q["questionType"]), "id", core.JNum(q, "questionType", 1))
		title := htmlTagRe.ReplaceAllString(core.JStr(q, "name"), "")
		optIDs, optTexts := []string{}, []string{}
		for _, o := range core.JArr(q["questionOptions"]) {
			opt := core.JObj(o)
			optIDs = append(optIDs, core.JStr(opt, "id"))
			optTexts = append(optTexts, core.JStr(opt, "content"))
		}
		raw := bankQuery(title, qtype, s.token, s.stateDir, s.root)
		ans := BankToAnswer(raw, qtype, optIDs, optTexts)
		if ans == "" {
			missing++
			short := title
			if len(short) > 20 {
				short = short[:20]
			}
			cb(hw.Name, float64(idx)*100/float64(total), "题目无答案："+short)
		}
		answers = append(answers, answer{eid, ans, qtype})
	}
	if missing > 0 { // require_all 默认 true
		s.debug("warn", fmt.Sprintf("%s：%d/%d 题无答案，整份跳过", hw.Name, missing, len(questions)))
		cb(hw.Name, 100, fmt.Sprintf("跳过：%d 题无答案", missing))
		return fmt.Errorf("%d 题无答案", missing)
	}
	saved := 0
	for _, a := range answers {
		if cancelled() {
			return nil
		}
		if a.ans == "" {
			continue
		}
		ansVal := a.ans
		if a.qtype == 3 {
			ansVal = `"` + ansVal + `"`
		}
		answerItem := fmt.Sprintf(`{"examId":"%s","recruitId":"%s","stuExamId":"%s","eid":"%s","schoolId":"625","deviceId":"","examType":"","fromType":3,"answer":%s,"dataIds":"","questionType":%d}`,
			examID, recruitID, sid, a.eid, ansVal, a.qtype)
		savePayload := fmt.Sprintf(`{"stuExamAnswer":[%s], "recruitId": "%s"}`, answerItem, recruitID)
		if _, err := s.examPost("/studentExam/gateway/t/v1/answer/saveStudentAnswer", savePayload); err != nil {
			cb(hw.Name, 100, "失败："+err.Error())
			return err
		}
		saved++
		time.Sleep(1200 * time.Millisecond)
	}
	submitPayload := fmt.Sprintf(`{"recruitId": "%s", "examId": "%s", "stuExamId": "%s", "achieveCount": "%d"}`,
		recruitID, examID, sid, saved)
	subRt, err := s.examPost("/studentExam/gateway/t/v1/answer/submit", submitPayload)
	if err != nil {
		cb(hw.Name, 100, "失败："+err.Error())
		return err
	}
	score := core.JStr(subRt, "score")
	cb(hw.Name, 100, fmt.Sprintf("已提交 %d/%d 题，得分 %s", saved, len(questions), score))
	s.debug("ok", fmt.Sprintf("%s 提交成功，得分 %s", hw.Name, score))
	return nil
}
