package platform

import (
	"errors"
	"fmt"
	"net/url"
	"os"
	"path/filepath"
	"strconv"
	"strings"
	"time"

	"coursehub/internal/core"
)

// 智慧树服务：四条课程线（知到 / Hike / AI / polymas）+ 作业 + 扫码登录。
const (
	zhsBASE     = "https://onlineservice-api.zhihuishu.com"
	zhsSTUDY    = "https://studyservice-api.zhihuishu.com"
	zhsHIKE     = "https://hikeservice.zhihuishu.com"
	zhsPASSPORT = "https://passport.zhihuishu.com"
	zhsHOMEWORK = "https://studentexam-api.zhihuishu.com"
	polymasHost = "https://cloudapi.polymas.com"
	polymasAPI  = polymasHost + "/student-course/student/index/teacherQueryStudentCourse"

	zhsIV       = "1g3qqdh4jvbskb9x"
	zhsHOMEKEY  = "7q9oko0vqb3la20r"
	zhsVIDEOKEY = "azp53h0kft7qi78q"
	zhsAIKEY    = "hw2fdlwcj4cs1mx7"
	zhsEXAMKEY  = "onbfhdyvz8x7otrp"
)

var zhsHeaders = map[string]string{
	"Origin":          "https://studyh5.zhihuishu.com",
	"Referer":         "https://studyh5.zhihuishu.com/",
	"Accept-Language": "zh-CN,zh;q=0.9,en;q=0.8",
}

// Zhs 是智慧树平台服务对象。
type Zhs struct {
	http                                          *core.Http
	homeCipher, videoCipher, aiCipher, examCipher *AesCipher
	ssoDone                                       bool
	stateDir                                      string // 存放 cookies.json / question-bank.json / qrcode.png
	token                                         string // 题库 token
	log                                           func(level, msg string)
}

func NewZhs(stateDir, token string, log func(level, msg string)) *Zhs {
	if log == nil {
		log = func(string, string) {}
	}
	s := &Zhs{
		http:        core.NewHttp(),
		homeCipher:  NewAes(zhsHOMEKEY, zhsIV),
		videoCipher: NewAes(zhsVIDEOKEY, zhsIV),
		aiCipher:    NewAes(zhsAIKEY, zhsIV),
		examCipher:  NewAes(zhsEXAMKEY, zhsIV),
		stateDir:    stateDir, token: token, log: log,
	}
	s.reloadCookies()
	return s
}

func (s *Zhs) debug(level, msg string) { s.log(level, msg) }

func (s *Zhs) cookiePath() string { return filepath.Join(s.stateDir, "cookies.json") }

func (s *Zhs) reloadCookies() {
	b, err := os.ReadFile(s.cookiePath())
	if err != nil {
		return
	}
	s.http.LoadCookies(string(b))
	uuid := s.parseUUID()
	if uuid != "" {
		s.http.SetCookie("exitRecod_"+uuid, "2")
	}
}

// CASLOGC 是 URL 编码的 JSON，取 uuid。
func (s *Zhs) parseUUID() string {
	v := s.http.Cookie("CASLOGC")
	if v == "" {
		return ""
	}
	decoded, err := url.QueryUnescape(v)
	if err != nil {
		decoded = v
	}
	return core.JStr(core.JObj(core.Parse(decoded)), "uuid")
}

// 加密 form：payload + dateFormate(ms) → AES(cipher) → secretStr&dateFormate。
func (s *Zhs) encryptedForm(jsonData string, cipher *AesCipher) (string, error) {
	ts := time.Now().UnixMilli()
	// Python json.dumps 默认带空格：{"status": 0, "pageNo": 1}
	spaced := strings.ReplaceAll(jsonData, ",", ", ")
	spaced = strings.ReplaceAll(spaced, ":", ": ")
	payload := strings.TrimSuffix(spaced, "}") + ", \"dateFormate\": " + strconv.FormatInt(ts, 10) + "}"
	secret, err := cipher.Encrypt(payload)
	if err != nil {
		return "", err
	}
	return "secretStr=" + url.QueryEscape(secret) + "&dateFormate=" + strconv.FormatInt(ts, 10), nil
}

// encryptedQuery 加密 form（无 dateFormate，作业域用）。
func (s *Zhs) encryptedQuery(payload string, cipher *AesCipher) (string, error) {
	secret, err := cipher.Encrypt(payload)
	if err != nil {
		return "", err
	}
	return "secretStr=" + url.QueryEscape(secret), nil
}

func esc(s2 string) string { return url.QueryEscape(s2) }

// jq 把不可信字符串转义为 JSON 字符串内容（不含两侧引号），用于通过 fmt.Sprintf
// 拼接 JSON 的既有协议链路。对合法取值输出不变，但能避免引号/反斜杠/控制字符破坏 JSON。
func jq(s string) string {
	var b strings.Builder
	for _, r := range s {
		switch r {
		case '\\':
			b.WriteString(`\\`)
		case '"':
			b.WriteString(`\"`)
		case '\b':
			b.WriteString(`\b`)
		case '\f':
			b.WriteString(`\f`)
		case '\n':
			b.WriteString(`\n`)
		case '\r':
			b.WriteString(`\r`)
		case '\t':
			b.WriteString(`\t`)
		default:
			if r < 0x20 {
				b.WriteString(fmt.Sprintf(`\u%04x`, r))
			} else {
				b.WriteRune(r)
			}
		}
	}
	return b.String()
}

// VideoInfo 单个视频任务（entryId 是 small lesson 的 id）。
type VideoInfo struct {
	VideoID, EntryID, LessonID, ChapterID string
	VideoSec                              int
	Done                                  bool
	RacID                                 string
}

// zhidaoQuery 知到加密查询（video_key + dateFormate，code==0，-12 要验证码）。
func (s *Zhs) zhidaoQuery(endpoint, jsonData string) (map[string]interface{}, error) {
	body, err := s.encryptedForm(jsonData, s.videoCipher)
	if err != nil {
		return nil, err
	}
	r, err := s.http.PostForm(endpoint, body, zhsHeaders)
	if err != nil {
		return nil, err
	}
	o := core.JObj(core.Parse(r.Body))
	code := core.JNum(o, "code", -999)
	if code == -12 {
		return nil, errors.New("CAPTCHA:需要验证码")
	}
	if code != 0 {
		return nil, fmt.Errorf("API code=%d %s", code, core.JStr(o, "message"))
	}
	return o, nil
}
