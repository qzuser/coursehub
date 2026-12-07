package platform

import (
	"fmt"
	"strconv"
	"strings"
	"time"

	"coursehub/internal/core"
)

// ─────────────────────────── 课程列表 ───────────────────────────

// Courses 四条课程线；deep=true 时逐门统计章节/视频进度。
func (s *Zhs) Courses(deep bool) ([]core.CourseRow, error) {
	s.reloadCookies()
	rows := []core.CourseRow{}
	if r, err := s.listZhidao(); err != nil {
		s.debug("warn", "知到课程读取失败："+err.Error())
	} else {
		rows = append(rows, r...)
	}
	if r, err := s.listHike(); err != nil {
		s.debug("warn", "Hike 课程读取失败："+err.Error())
	} else {
		rows = append(rows, r...)
	}
	if r, err := s.listAi(); err != nil {
		s.debug("warn", "AI 课程读取失败："+err.Error())
	} else {
		rows = append(rows, r...)
	}
	if r, err := s.listPolymas(); err != nil {
		s.debug("warn", "polymas 课程读取失败："+err.Error())
	} else {
		rows = append(rows, r...)
	}
	if deep {
		for i := range rows {
			row := &rows[i]
			var total, done int
			var err error
			switch row.Extra["kind"] {
			case "zhidao":
				total, done, err = s.statZhidao(*row)
			case "hike":
				total, done, err = s.statHike(*row)
			case "polymas":
				total, done, err = s.statPolymas(*row)
			default:
				continue
			}
			if err != nil {
				row.Status = "统计失败：" + err.Error()
				s.debug("warn", row.Name+" 统计失败："+err.Error())
				continue
			}
			row.Total, row.Done = total, done
			if total > 0 && done >= total {
				row.Status = "已完成"
			} else if total > 0 {
				row.Status = fmt.Sprintf("待刷 %d", total-done)
			} else {
				row.Status = "无视频"
			}
		}
	}
	return rows, nil
}

func isRealVideo(id string) bool { return id != "" && id != "0" }

// collectVideos 展开 videolist 的 videoChapterDtos。单视频课 small.id=0，lessonVideoIds 传空。
func collectVideos(chapters interface{}, rac string) []VideoInfo {
	out := []VideoInfo{}
	for _, chObj := range core.JArr(chapters) {
		ch := core.JObj(chObj)
		chapterID := core.JStr(ch, "id")
		for _, lessonObj := range core.JArr(ch["videoLessons"]) {
			lesson := core.JObj(lessonObj)
			lessonID := core.JStr(lesson, "id")
			smalls := core.JArr(lesson["videoSmallLessons"])
			if len(smalls) == 0 {
				vid := core.JStr(lesson, "videoId")
				if !isRealVideo(vid) {
					continue
				}
				out = append(out, VideoInfo{
					VideoID: vid, EntryID: "0", LessonID: lessonID, ChapterID: chapterID,
					VideoSec: core.JNum(lesson, "videoSec", 0),
					Done:     core.JNum(lesson, "watchState", 0) == 1 || core.JNum(lesson, "isStudiedLesson", 0) == 1,
					RacID:    rac,
				})
				continue
			}
			for _, smallObj := range smalls {
				small := core.JObj(smallObj)
				vid := core.JStr(small, "videoId")
				if !isRealVideo(vid) {
					continue
				}
				entryID := core.JStr(small, "id")
				if entryID == "" {
					entryID = lessonID
				}
				sLessonID := core.JStr(small, "lessonId")
				if sLessonID == "" {
					sLessonID = lessonID
				}
				sChapterID := core.JStr(small, "chapterId")
				if sChapterID == "" {
					sChapterID = chapterID
				}
				out = append(out, VideoInfo{
					VideoID: vid, EntryID: entryID, LessonID: sLessonID, ChapterID: sChapterID,
					VideoSec: core.JNum(small, "videoSec", 0),
					Done:     core.JNum(small, "watchState", 0) == 1,
					RacID:    rac,
				})
			}
		}
	}
	return out
}

// queryWatchState 调 queryStuyInfo 拿真实 watchState：优先 lv 维度（entryId），否则 lesson 维度。
func (s *Zhs) queryWatchState(videos []VideoInfo, recruitID string) map[string]bool {
	out := map[string]bool{}
	if len(videos) == 0 {
		return out
	}
	lessonSet := map[string]bool{}
	lessonIDs, videoIDs := []string{}, []string{}
	for _, v := range videos {
		if isRealVideo(v.LessonID) && !lessonSet[v.LessonID] {
			lessonIDs = append(lessonIDs, v.LessonID)
			lessonSet[v.LessonID] = true
		}
	}
	for _, v := range videos {
		if isRealVideo(v.EntryID) {
			videoIDs = append(videoIDs, v.EntryID)
		}
	}
	joined := func(a []string) string { return "[" + strings.Join(a, ", ") + "]" }
	rID := recruitID
	if rID == "" {
		rID = "0"
	}
	payload := fmt.Sprintf(`{"lessonIds": %s, "lessonVideoIds": %s, "recruitId": %s}`,
		joined(lessonIDs), joined(videoIDs), rID)
	o, err := s.zhidaoQuery(zhsSTUDY+"/gateway/t/v1/learning/queryStuyInfo", payload)
	if err != nil {
		s.debug("warn", "queryStuyInfo 失败："+err.Error())
		return out
	}
	d := core.JObj(o["data"])
	lv, ls := core.JObj(d["lv"]), core.JObj(d["lesson"])
	for _, v := range videos {
		st := core.JObj(lv[v.EntryID])
		if len(st) == 0 {
			st = core.JObj(ls[v.LessonID])
		}
		out[v.VideoID] = core.JNum(st, "watchState", 0) == 1
	}
	return out
}

// statZhidao: videolist 拿全部视频 + queryStuyInfo 拿真实 watchState。
func (s *Zhs) statZhidao(row core.CourseRow) (int, int, error) {
	rac := row.Extra["rac"]
	if rac == "" {
		return 0, 0, nil
	}
	body, err := s.encryptedForm(`{"recruitAndCourseId":"`+rac+`"}`, s.videoCipher)
	if err != nil {
		return 0, 0, err
	}
	r, err := s.http.PostForm(zhsSTUDY+"/gateway/t/v1/learning/videolist", body, zhsHeaders)
	if err != nil {
		return 0, 0, err
	}
	vd := core.JObj(core.JObj(core.Parse(r.Body))["data"])
	videos := collectVideos(vd["videoChapterDtos"], rac)
	if len(videos) == 0 {
		return 0, 0, nil
	}
	states := s.queryWatchState(videos, row.Extra["recruitId"])
	done := 0
	for _, v := range videos {
		if st, ok := states[v.VideoID]; ok {
			if st {
				done++
			}
		} else if v.Done {
			done++
		}
	}
	return len(videos), done, nil
}

// statHike 递归统计资源树里 studyTime >= totalTime*0.91 的节点。
func (s *Zhs) statHike(row core.CourseRow) (int, int, error) {
	cid := row.Extra["courseId"]
	if cid == "" {
		return 0, 0, nil
	}
	u := "https://studyresources.zhihuishu.com/studyResources/stuResouce/queryResourceMenuTree?courseId=" + cid + "&_=" + strconv.FormatInt(time.Now().UnixMilli(), 10)
	r, err := s.http.Get(u, zhsHeaders)
	if err != nil {
		return 0, 0, err
	}
	acc := []int{0, 0}
	countHikeNodes(core.Parse(r.Body), acc)
	return acc[0], acc[1], nil
}

func countHikeNodes(node interface{}, acc []int) {
	switch x := node.(type) {
	case map[string]interface{}:
		total := core.JFloat(x, "totalTime", 0)
		if total > 0 {
			acc[0]++
			if core.JFloat(x, "studyTime", 0) >= total*0.91 {
				acc[1]++
			}
		}
		for _, v := range x {
			countHikeNodes(v, acc)
		}
	case []interface{}:
		for _, v := range x {
			countHikeNodes(v, acc)
		}
	}
}
