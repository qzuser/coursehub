package platform

import (
	"fmt"
	"math"
	"strings"

	"coursehub/internal/core"
)

// ---------- HTML 解析 ----------

// decodeCourseList 解析 courselistdata 返回的 div.course 列表。
func decodeCourseList(page string) []courseInfo {
	out := []courseInfo{}
	starts := []int{}
	for _, loc := range reDivAny.FindAllStringIndex(page, -1) {
		for _, tok := range strings.Fields(attr(page[loc[0]:loc[1]], "class")) {
			if strings.EqualFold(tok, "course") {
				starts = append(starts, loc[0])
				break
			}
		}
	}
	for i, st := range starts {
		en := len(page)
		if i+1 < len(starts) {
			en = starts[i+1]
		}
		seg := page[st:en]
		if strings.Contains(seg, "not-open-tip") {
			continue
		}
		var clazzID, courseID string
		for _, tag := range reInputTag.FindAllString(seg, -1) {
			cls := strings.ToLower(attr(tag, "class") + " " + attr(tag, "id"))
			if strings.Contains(cls, "clazzid") && clazzID == "" {
				clazzID = attr(tag, "value")
			} else if strings.Contains(cls, "courseid") && courseID == "" {
				courseID = attr(tag, "value")
			}
		}
		href, cpi := "", ""
		if m := reAnchor.FindStringSubmatch(seg); len(m) >= 2 {
			href = m[1]
		}
		if m := reCPI.FindStringSubmatch(href); len(m) >= 2 {
			cpi = m[1]
		}
		title := ""
		if tag := reNameTag.FindString(seg); tag != "" {
			title = attr(tag, "title")
		}
		if title == "" {
			if m := reCourseName.FindStringSubmatch(seg); len(m) >= 2 {
				title = cleanText(m[1])
			}
		}
		if clazzID != "" && courseID != "" {
			out = append(out, courseInfo{courseID, clazzID, cpi, title})
		}
	}
	return out
}

// decodeFolders 解析 interaction 页里的课程文件夹 id。
func decodeFolders(page string) []string {
	out := []string{}
	for _, ul := range reFileList.FindAllString(page, -1) {
		for _, m := range reLiFileID.FindAllStringSubmatch(ul, -1) {
			if m[1] != "" {
				out = append(out, m[1])
			}
		}
	}
	return out
}

// extractMArg 提取 knowledge/cards 页面里的 mArg JSON。
func extractMArg(page string) map[string]interface{} {
	if m := reMAArg.FindStringSubmatch(page); len(m) >= 2 {
		return core.JObj(core.Parse(m[1]))
	}
	return map[string]interface{}{}
}

// checkboxValue 取章节 li 里 checkbox 的 value（knowledgeid）。
func checkboxValue(li string) string {
	for _, tag := range reInputTag.FindAllString(li, -1) {
		if strings.EqualFold(attr(tag, "type"), "checkbox") {
			if v := attr(tag, "value"); v != "" {
				return v
			}
		}
	}
	return ""
}

// pointTitle 取章节标题。
func pointTitle(li, fallback string) string {
	if m := reClickTitle.FindStringSubmatch(li); len(m) >= 2 {
		if t := cleanText(m[1]); t != "" {
			return t
		}
	}
	return fallback
}

func isLoginPage(page string) bool {
	lower := strings.ToLower(page)
	return strings.Contains(page, "passport2.chaoxing.com") || strings.Contains(lower, "login")
}

// ---------- 课程列表 / 进度 ----------

func studentCourseURL(courseID, clazzID, cpi string) string {
	return studentURL + "?courseid=" + courseID + "&clazzid=" + clazzID + "&cpi=" + cpi + "&ut=s"
}

func cardsPageURL(clazzID, courseID, knowID, cpi, num string) string {
	return cardsURL + "?clazzid=" + clazzID + "&courseid=" + courseID + "&knowledgeid=" + knowID +
		"&ut=s&cpi=" + cpi + "&v=2025-0424-1038-3&mooc2=1&num=" + num
}

// findInfo 优先用 CourseRow.Extra 里的 clazzId/cpi，缺失时回源列表查询。
func (s *Chaoxing) findInfo(key string, extra map[string]string) *courseInfo {
	if extra != nil {
		if cl := extra["clazzId"]; cl != "" {
			return &courseInfo{CourseID: key, ClazzID: cl, CPI: extra["cpi"]}
		}
	}
	r, err := s.http.PostForm(listURL, listBody, map[string]string{"Referer": listReferer})
	if err != nil {
		return nil
	}
	for _, c := range decodeCourseList(r.Body) {
		if c.CourseID == key {
			cp := c
			return &cp
		}
	}
	return nil
}

// Courses 列课程；deep=true 时额外统计章节视频进度。
func (s *Chaoxing) Courses(deep bool) ([]core.CourseRow, error) {
	s.reloadCookies()
	if s.http.Cookie("_uid") == "" && s.http.Cookie("UID") == "" {
		return nil, fmt.Errorf("学习通还没登录（缺少 _uid）")
	}
	r, err := s.http.PostForm(listURL, listBody, map[string]string{"Referer": listReferer})
	if err != nil {
		return nil, err
	}
	if !r.OK() || isLoginPage(r.Body) {
		return nil, fmt.Errorf("学习通 cookie 已失效（返回登录页）")
	}
	infos := decodeCourseList(r.Body)

	// 文件夹里的课程（不带 Referer）
	if inter, err := s.http.Get(interactionURL, nil); err == nil {
		for _, fid := range decodeFolders(inter.Body) {
			fb := "courseType=1&courseFolderId=" + fid + "&query=&superstarClass=0"
			if fr, err := s.http.PostForm(listURL, fb, nil); err == nil {
				infos = append(infos, decodeCourseList(fr.Body)...)
			}
		}
	}

	rows := make([]core.CourseRow, 0, len(infos))
	for _, c := range infos {
		total, done, status := 0, 0, "待统计"
		if deep {
			t, d, e := s.decodeVideoProgress(c.CourseID, c.ClazzID, c.CPI)
			if e != nil {
				status = "统计失败：" + e.Error()
			} else {
				total, done = t, d
				if total > 0 && done >= total {
					status = "视频已完成"
				} else if total > 0 {
					status = fmt.Sprintf("待刷视频 %d", total-done)
				} else {
					status = "无视频任务"
				}
			}
		}
		rows = append(rows, core.CourseRow{
			Platform: "chaoxing", Key: c.CourseID, Name: c.Title,
			Total: total, Done: done, Status: status,
			Extra: map[string]string{"clazzId": c.ClazzID, "cpi": c.CPI},
		})
	}
	return rows, nil
}

// decodeVideoProgress 统计章节视频口径进度（workid 不计）。
func (s *Chaoxing) decodeVideoProgress(courseID, clazzID, cpi string) (int, int, error) {
	r, err := s.http.Get(studentCourseURL(courseID, clazzID, cpi), nil)
	if err != nil {
		return 0, 0, err
	}
	total, doneAcc := 0, 0.0
	for _, li := range reLiBlock.FindAllString(r.Body, -1) {
		if !reCurID.MatchString(li) {
			continue
		}
		total++
		knowID := checkboxValue(li)
		if knowID == "" {
			if strings.Contains(li, "catalog_state") && strings.Contains(li, "icon_yiwanc") {
				doneAcc++
			}
			continue
		}
		cr, err := s.http.Get(cardsPageURL(clazzID, courseID, knowID, cpi, "0"), nil)
		if err == nil {
			doneAcc += videoPassedRatio(cr.Body)
		} else if strings.Contains(li, "catalog_state") && strings.Contains(li, "icon_yiwanc") {
			doneAcc++
		}
	}
	return total, int(math.Round(doneAcc)), nil
}
