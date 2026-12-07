package web

import (
	"fmt"

	"coursehub/internal/core"
	"coursehub/internal/platform"
)

// Wire 把平台实现接到 Server 的函数变量上。
func (s *Server) Wire() {
	stateOf := func(account string) string {
		slug := account
		if slug == "" {
			slug = s.profiles.Current()
		}
		return s.profiles.Profile(slug).StateDir()
	}

	zhsOf := func(slug string) *platform.Zhs {
		return platform.NewZhs(stateOf(slug), "", func(level, msg string) { s.log(level, msg) })
	}
	icveOf := func(slug string) *platform.Icve {
		ic := platform.NewIcveRoot(s.Root())
		_ = ic.LoadAuthRoot(s.Root(), slug)
		return ic
	}
	cxOf := func(slug string) *platform.Chaoxing { return platform.NewChaoxing(stateOf(slug)) }

	s.CoursesFn = func(plat, account string, deep bool) ([]core.CourseRow, error) {
		slug := account
		if slug == "" {
			slug = s.profiles.Current()
		}
		switch plat {
		case "zhs":
			return zhsOf(slug).Courses(deep)
		case "icve":
			return icveOf(slug).Courses(deep)
		case "chaoxing":
			return cxOf(slug).Courses(deep)
		}
		return nil, fmt.Errorf("未知平台：%s", plat)
	}

	s.HomeworkFn = func(plat, account string) []core.HomeworkItem {
		slug := account
		if slug == "" {
			slug = s.profiles.Current()
		}
		switch plat {
		case "zhs":
			return zhsOf(slug).ScanHomework()
		case "icve":
			return icveOf(slug).ScanHomework()
		case "chaoxing":
			return cxOf(slug).ScanHomework()
		}
		return nil
	}

	s.BrushFn = func(plat, account string, rows []core.CourseRow, cb func(string, float64, string)) error {
		slug := account
		if slug == "" {
			slug = s.profiles.Current()
		}
		switch plat {
		case "zhs":
			return zhsOf(slug).Brush(rows, cb)
		case "icve":
			return icveOf(slug).Brush(rows, cb)
		case "chaoxing":
			return cxOf(slug).Brush(rows, cb)
		}
		return fmt.Errorf("未知平台：%s", plat)
	}

	s.DoHomeworkFn = func(account string, keys []string, cb func(string, float64, string), stop func() bool) error {
		slug := account
		if slug == "" {
			slug = s.profiles.Current()
		}
		return zhsOf(slug).DoHomework(keys, cb, stop)
	}

	s.VerifyFn = func() []map[string]interface{} {
		out := []map[string]interface{}{}
		for _, p := range s.profiles.List() {
			slug := p[0]
			out = append(out, core.M("slug", slug, "name", p[1],
				"zhs", zhsOf(slug).VerifyLogin(),
				"icve", icveOf(slug).VerifyLogin(),
				"chaoxing", cxOf(slug).VerifyLogin()))
		}
		return out
	}

	s.LoginStartFn = func(plat, slug string) (string, string, error) {
		if plat == "chaoxing" {
			sess, err := platform.StartCxQRRoot(s.Root(), slug)
			if err != nil {
				return "", "", err
			}
			return sess.ID, sess.QR, nil
		}
		sess, err := zhsOf(slug).StartQR(slug)
		if err != nil {
			return "", "", err
		}
		return sess.ID, sess.QR, nil
	}

	s.LoginPollFn = func(plat, id string) map[string]interface{} {
		// 学习通会话由 PollCxQR 按 CXQ id 查找；其余交给智慧树轮询。
		var sess *platform.QRSession
		if plat == "chaoxing" || (len(id) >= 3 && id[:3] == "CXQ") {
			if cx := platform.PollCxQR(id); cx != nil {
				sess = &platform.QRSession{ID: cx.ID, Slug: cx.Slug, Platform: cx.Platform,
					QR: cx.QR, State: cx.State, Message: cx.Message}
			}
		} else {
			sess = platform.PollQR(id)
		}
		if sess != nil {
			return core.M("id", sess.ID, "slug", sess.Slug, "platform", sess.Platform,
				"qr", sess.QR, "state", sess.State, "message", sess.Message)
		}
		return nil
	}

	s.LoginPwdFn = func(slug, user, pass string) (bool, string) {
		return platform.LoginPasswordRoot(s.Root(), slug, user, pass)
	}
	s.SaveTokenFn = func(slug, token string) error {
		return platform.SaveTokenRoot(s.Root(), slug, token)
	}
}
