package platform

import (
	"encoding/base64"
	"errors"
	"fmt"
	"strconv"
	"strings"
	"time"

	"coursehub/internal/core"
)

// durationStr 秒数 → 0:01:40（对齐 Java Duration.ofSeconds().toString()）。
func durationStr(sec int) string {
	if sec < 0 {
		sec = 0
	}
	h, m, s := sec/3600, (sec%3600)/60, sec%60
	if h > 0 {
		return fmt.Sprintf("%d:%02d:%02d", h, m, s)
	}
	return fmt.Sprintf("%d:%02d", m, s)
}

// prelearningNote 预学习令牌：[zwsds(base64 token), server_time]。
func (s *Zhs) prelearningNote(v VideoInfo, recruitID, courseID string) (string, int, error) {
	data := fmt.Sprintf(`{"ccCourseId":%s,"chapterId":%s,"isApply":1,"lessonId":%s,"lessonVideoId":%s,"recruitId":%s,"videoId":%s}`,
		courseID, numOrZero(v.ChapterID), numOrZero(v.LessonID), numOrZero(v.VideoID), numOrZero(recruitID), numOrZero(v.VideoID))
	o, err := s.zhidaoQuery(zhsSTUDY+"/gateway/t/v1/learning/prelearningNote", data)
	if err != nil {
		return "", 0, err
	}
	dto := core.JObj(core.JObj(core.JObj(o["data"])["studiedLessonDto"]))
	tokenID := core.JStr(dto, "id")
	if tokenID == "" {
		tokenID = "0"
	}
	token := base64.StdEncoding.EncodeToString([]byte(tokenID))
	serverTime, _ := strconv.Atoi(core.JStr(dto, "studyTotalTime"))
	return token, serverTime, nil
}

func numOrZero(s string) string {
	if _, err := strconv.ParseInt(s, 10, 64); err == nil {
		return s
	}
	return "0"
}

func minInt(a, b int) int {
	if a < b {
		return a
	}
	return b
}

// playVideo 把 played 从 serverTime 推到 videoSec*0.91，每 5 秒一跳，每 30 秒窗口上报。
func (s *Zhs) playVideo(v VideoInfo, recruitID, courseID, uuid string,
	cb func(string, float64, string), idx, total int) error {
	if v.Done {
		cb(v.VideoID, 100, "已完成跳过")
		return nil
	}
	end := int(float64(v.VideoSec) * 0.91)
	if end < 1 {
		end = 1
	}
	token, serverTime, err := s.prelearningNote(v, recruitID, courseID)
	if err != nil {
		return err
	}
	wp := NewWatchPoint()
	played := serverTime
	if played < 0 {
		played = 0
	}
	delta := 0
	for tick := 0; tick < 3600 && played < end; tick++ {
		played = minInt(end, played+5)
		delta += 5
		wp.Add(played)
		if delta >= 30 || played >= end {
			raw := []interface{}{recruitID, v.LessonID, v.EntryID, v.VideoID, v.ChapterID, "0",
				delta, played, durationStr(minInt(v.VideoSec, played)), uuid + "zhs"}
			sdsew := NewEvEncode("zzpttjd").Encode(raw)
			data := fmt.Sprintf(`{"ewssw":"%s","sdsew":"%s","zwsds":"%s","courseId":%s}`,
				wp.Get(), sdsew, token, numOrZero(courseID))
			body, err := s.encryptedForm(data, s.videoCipher)
			if err != nil {
				return err
			}
			r, err := s.http.PostForm(zhsSTUDY+"/gateway/t/v1/learning/saveDatabaseIntervalTimeV2", body, zhsHeaders)
			if err != nil {
				s.debug("warn", "上报异常 "+err.Error())
				continue
			}
			o := core.JObj(core.Parse(r.Body))
			code := core.JNum(o, "code", -999)
			if code == -12 {
				return fmt.Errorf("CAPTCHA:需要验证码")
			}
			if code == -10 { // 多窗口：刷 token 重试一次
				time.Sleep(3 * time.Second)
				token, serverTime, err = s.prelearningNote(v, recruitID, courseID)
				if err != nil {
					return err
				}
				if serverTime > played {
					played = serverTime
				}
				continue
			}
			if code == -9 {
				return fmt.Errorf("学习时长已达上限(-9)")
			}
			if code != 0 {
				s.debug("warn", fmt.Sprintf("上报 code=%d，重试", code))
				continue
			}
			delta = 0
			wp.Reset()
			wp.Add(played)
			cb(v.VideoID, float64(idx)*100/float64(maxInt(1, total))+float64(played)/float64(end)*100/float64(maxInt(1, total)),
				fmt.Sprintf("进度 %d/%ds", played, end))
		}
	}
	cb(v.VideoID, float64(idx+1)*100/float64(maxInt(1, total)), "完成")
	return nil
}

// Brush 刷课主入口：知到 videolist→prelearningNote→saveDatabaseIntervalTimeV2 + polymas。
func (s *Zhs) Brush(rows []core.CourseRow, cb func(string, float64, string)) error {
	s.reloadCookies()
	uuid := s.parseUUID()
	if len(rows) == 0 {
		cb("无课程", 100, "没有选中课程")
		return nil
	}
	failures := []error{}
	for _, row := range rows {
		if row.Extra["kind"] == "polymas" {
			if err := s.brushPolymas(row, cb); err != nil {
				s.debug("warn", row.Name+"："+err.Error())
				failures = append(failures, fmt.Errorf("%s：%w", row.Name, err))
			}
			continue
		}
		rac := row.Extra["rac"]
		recruitID := row.Extra["recruitId"]
		cid := row.Extra["courseId"]
		if rac == "" {
			cb(row.Name, 100, "跳过：缺少 racId")
			continue
		}
		// 跨站登录（study 域种 SESSION）——刷课前置，缺了上报会 421 无权限
		fromurl := "https://studyh5.zhihuishu.com/videoStudy.html#/studyVideo?recruitAndCourseId=" + rac
		if _, err := s.http.Get(zhsSTUDY+"/login/gologin?fromurl="+esc(fromurl), zhsHeaders); err != nil {
			s.debug("warn", "gologin 失败："+err.Error())
			failures = append(failures, fmt.Errorf("%s gologin：%w", row.Name, err))
		}
		if recruitID == "" || recruitID == "0" {
			qo, err := s.zhidaoQuery(zhsSTUDY+"/gateway/t/v1/learning/queryCourse",
				fmt.Sprintf(`{"recruitAndCourseId":"%s"}`, rac))
			if err != nil {
				cb(row.Name, 100, "queryCourse 失败："+err.Error())
				failures = append(failures, fmt.Errorf("%s queryCourse：%w", row.Name, err))
				continue
			}
			qd := core.JObj(qo["data"])
			recruitID = core.JStr(qd, "recruitId")
			cid = core.JStr(core.JObj(qd["courseInfo"]), "courseId")
		}
		vo, err := s.zhidaoQuery(zhsSTUDY+"/gateway/t/v1/learning/videolist",
			fmt.Sprintf(`{"recruitAndCourseId":"%s"}`, rac))
		if err != nil {
			s.debug("warn", row.Name+" videolist："+err.Error())
			failures = append(failures, fmt.Errorf("%s videolist：%w", row.Name, err))
			continue
		}
		vd := core.JObj(vo["data"])
		videos := collectVideos(vd["videoChapterDtos"], rac)
		states := s.queryWatchState(videos, recruitID)
		pending := []VideoInfo{}
		for _, v := range videos {
			if st, ok := states[v.VideoID]; ok {
				if !st {
					pending = append(pending, v)
				}
			} else if !v.Done {
				pending = append(pending, v)
			}
		}
		s.debug("info", fmt.Sprintf("%s：%d 个视频，待刷 %d", row.Name, len(videos), len(pending)))
		cb(row.Name, 0, fmt.Sprintf("待刷 %d 个视频", len(pending)))
		if recruitID == "" {
			recruitID = "0"
		}
		if cid == "" {
			cid = "0"
		}
		stopped := false
		for i, v := range pending {
			if err := s.playVideo(v, recruitID, cid, uuid, cb, i+1, len(pending)); err != nil {
				if strings.HasPrefix(err.Error(), "CAPTCHA") {
					s.debug("err", "需要验证码，停止刷课")
					cb(row.Name, 100, "需要验证码，已停止")
					failures = append(failures, fmt.Errorf("%s：%w", row.Name, err))
					stopped = true
					break
				}
				s.debug("warn", v.VideoID+"："+err.Error())
				failures = append(failures, fmt.Errorf("%s %s：%w", row.Name, v.VideoID, err))
			}
		}
		if stopped {
			return errors.Join(failures...)
		}
		cb(row.Name, 100, fmt.Sprintf("课程完成 %d 个", len(pending)))
	}
	return errors.Join(failures...)
}
