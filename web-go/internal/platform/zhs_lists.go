package platform

import (
	"errors"
	"fmt"
	"strconv"
	"time"

	"coursehub/internal/core"
)

// listZhidao 知到：POST share/queryShareCourseInfo，AES(home_key) 加密，分页。
func (s *Zhs) listZhidao() ([]core.CourseRow, error) {
	out := []core.CourseRow{}
	page, total := 1, 0
	for {
		body, err := s.encryptedForm(fmt.Sprintf(`{"status":0,"pageNo":%d,"pageSize":5}`, page), s.homeCipher)
		if err != nil { return out, err }
		r, err := s.http.PostForm(zhsBASE+"/gateway/t/v1/student/course/share/queryShareCourseInfo", body, zhsHeaders)
		if err != nil { return out, err }
		o := core.JObj(core.Parse(r.Body))
		code := core.JNum(o, "code", -1)
		if code == -12 { return out, errors.New("需要验证码（-12）") }
		if code != 200 { return out, fmt.Errorf("接口 code=%d", code) }
		result := core.JObj(o["result"])
		if page == 1 { total = core.JNum(result, "totalCount", 0) }
		for _, item := range core.JArr(result["courseOpenDtos"]) {
			c := core.JObj(item)
			name := core.JStr(c, "courseName")
			rac := core.JStr(c, "secret")
			if rac == "" { rac = core.JStr(c, "recruitAndCourseId") }
			cid := extractCourseID(c)
			recruitID := strconv.Itoa(core.JNum(c, "recruitId", 0))
			extra := map[string]string{"kind": "zhidao", "rac": rac, "recruitId": recruitID, "courseId": cid}
			key := cid
			if rac != "" { key = rac }
			out = append(out, core.CourseRow{Platform: "zhs", Key: key, Name: "[知到] " + name, Status: "待统计", Extra: extra})
		}
		page++
		if !(total > 0 && (page-1)*5 < total) { break }
	}
	return out, nil
}

func extractCourseID(c map[string]interface{}) string {
	if top := core.JNum(c, "courseId", 0); top > 0 { return strconv.Itoa(top) }
	return strconv.Itoa(core.JNum(core.JObj(c["courseInfo"]), "courseId", 0))
}

// listHike Hike：GET getMyCourseList，明文，带 uuid + data 时间。
func (s *Zhs) listHike() ([]core.CourseRow, error) {
	out := []core.CourseRow{}
	uuid := s.parseUUID()
	now := time.Now().UTC().Format("2006-01-02T15:04:05.000Z")
	u := fmt.Sprintf("%s/student/course/aided/getMyCourseList?uuid=%s&data=%s&_=%d",
		zhsHIKE, esc(uuid), esc(now), time.Now().UnixMilli())
	r, err := s.http.Get(u, zhsHeaders)
	if err != nil { return out, err }
	o := core.JObj(core.Parse(r.Body))
	if _, ok := o["code"]; ok {
		if c := core.JNum(o, "code", -1); c != 200 { return out, fmt.Errorf("Hike code=%d", c) }
	}
	for _, item := range core.JArr(core.JObj(o["result"])["startInngcourseList"]) {
		c := core.JObj(item)
		cid := strconv.Itoa(core.JNum(c, "courseId", 0))
		out = append(out, core.CourseRow{
			Platform: "zhs", Key: cid, Name: "[Hike] " + core.JStr(c, "courseName"), Status: "待统计",
			Extra: map[string]string{"kind": "hike", "courseId": cid},
		})
	}
	return out, nil
}

// listAi AI 智慧课程：POST queryStudentAICourseList，AES(home_key)，code==0。
func (s *Zhs) listAi() ([]core.CourseRow, error) {
	out := []core.CourseRow{}
	body, err := s.encryptedForm(`{"status":3}`, s.homeCipher)
	if err != nil { return out, err }
	r, err := s.http.PostForm(zhsBASE+"/gateway/t/v1/student/queryStudentAICourseList", body, zhsHeaders)
	if err != nil { return out, err }
	o := core.JObj(core.Parse(r.Body))
	if c := core.JNum(o, "code", -1); c != 0 { return out, fmt.Errorf("AI code=%d", c) }
	for _, item := range core.JArr(o["rt"]) {
		c := core.JObj(item)
		name := core.JStr(c, "courseName")
		if name == "" { name = "(未命名)" }
		cid := strconv.Itoa(core.JNum(c, "courseId", 0))
		out = append(out, core.CourseRow{Platform: "zhs", Key: cid, Name: "[AI] " + name, Status: "AI 智课，暂不统计"})
	}
	return out, nil
}

// listPolymas polymas：POST 明文 JSON，全量 cookie 跨域发送。
func (s *Zhs) listPolymas() ([]core.CourseRow, error) {
	out := []core.CourseRow{}
	uuid := s.parseUUID()
	if uuid == "" { return out, nil }
	now := time.Now().UTC().Format("2006-01-02T15:04:05.000Z")
	body := fmt.Sprintf(`{"term":"","status":0,"keyword":"","crateCourseType":"","page":1,"size":50,"allCourse":true,"uuid":"%s","date":"%s"}`, uuid, now)
	h := map[string]string{
		"Content-Type": "application/json;charset=UTF-8",
		"Origin": "https://hike-teaching-center.polymas.com",
		"Referer": "https://hike-teaching-center.polymas.com/",
		"uuid": uuid,
	}
	r, err := s.http.PostJSON(polymasAPI, body, h)
	if err != nil { return out, err }
	o := core.JObj(core.Parse(r.Body))
	if o["success"] != true { return out, nil }
	for _, item := range core.JArr(core.JObj(o["data"])["list"]) {
		c := core.JObj(item)
		name := core.JStr(c, "courseName")
		if name == "" { name = "(未命名)" }
		cid := core.JStr(c, "courseId") // polymas 的 courseId 是字符串
		term := 0
		if terms := core.JArr(c["terms"]); len(terms) > 0 {
			term, _ = strconv.Atoi(fmt.Sprint(terms[0]))
		}
		extra := map[string]string{"kind": "polymas", "courseId": cid, "term": strconv.Itoa(term), "classId": core.JStr(c, "classId")}
		out = append(out, core.CourseRow{Platform: "zhs", Key: cid, Name: "[AI智课] " + name, Status: "待统计", Extra: extra})
	}
	return out, nil
}
