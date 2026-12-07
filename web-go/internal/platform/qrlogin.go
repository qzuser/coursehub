package platform

import (
	"encoding/base64"
	"fmt"
	"os"
	"path/filepath"
	"strconv"
	"sync"
	"sync/atomic"
	"time"

	"coursehub/internal/core"
)

// qrSeq 保证会话 ID 在同一毫秒内也不重复。
var qrSeq atomic.Int64

// maxQRSessions 限制智慧树二维码轮询会话数量，避免反复启动登录堆积 goroutine。
const maxQRSessions = 16

// QRSession 扫码登录会话。
type QRSession struct {
	ID, Slug, QR, State, Message string
	Platform                     string // "zhs"
	Created                      time.Time
	mu                           sync.RWMutex
	done                         chan struct{}
	doneOnce                     sync.Once
}

// Done 返回会话结束（成功/失败/过期/被清理）通知。
func (s *QRSession) Done() <-chan struct{} { return s.done }

func (s *QRSession) finish() {
	if s.done != nil {
		s.doneOnce.Do(func() { close(s.done) })
	}
}

// isTerminal 判断状态是否已到终态。
func isQRTerminal(state string) bool {
	switch state {
	case "success", "failed", "expired":
		return true
	}
	return false
}

func (s *QRSession) snapshot() *QRSession {
	s.mu.RLock()
	defer s.mu.RUnlock()
	return &QRSession{ID: s.ID, Slug: s.Slug, QR: s.QR, State: s.State, Message: s.Message, Platform: "zhs"}
}

var qrSessions = struct {
	sync.RWMutex
	m map[string]*QRSession
}{m: map[string]*QRSession{}}

// StartQR 发起扫码登录，后台轮询；返回带二维码的 session。
func (s *Zhs) StartQR(slug string) (*QRSession, error) {
	// 毫秒时间戳 + 进程内原子计数，避免同一毫秒内随机碰撞。
	id := "Q" + strconv.FormatInt(time.Now().UnixMilli(), 10) + "-" + strconv.FormatInt(qrSeq.Add(1), 10)
	sess := &QRSession{ID: id, Slug: slug, State: "waiting", Platform: "zhs", Created: time.Now(), done: make(chan struct{})}
	qrSessions.Lock()
	// 清理超过 10 分钟或已到终态的旧会话，避免长期运行内存无限增长；同时通知后台轮询退出。
	cutoff := time.Now().Add(-10 * time.Minute)
	for k, old := range qrSessions.m {
		old.mu.RLock()
		terminal := isQRTerminal(old.State) || old.Created.Before(cutoff)
		old.mu.RUnlock()
		if terminal {
			old.finish()
			delete(qrSessions.m, k)
		}
	}
	// 达上限时淘汰最早创建的会话，避免长期运行堆积 goroutine。
	for len(qrSessions.m) >= maxQRSessions {
		var oldestKey string
		var oldest *QRSession
		for k, old := range qrSessions.m {
			if oldest == nil || old.Created.Before(oldest.Created) {
				oldestKey, oldest = k, old
			}
		}
		if oldest == nil {
			break
		}
		oldest.finish()
		delete(qrSessions.m, oldestKey)
	}
	qrSessions.m[id] = sess
	qrSessions.Unlock()
	go s.runLogin(sess)
	// 等二维码就绪（最多 8 秒）
	for i := 0; i < 80; i++ {
		sess.mu.RLock()
		ready := sess.QR != "" || sess.State != "waiting"
		sess.mu.RUnlock()
		if ready {
			break
		}
		time.Sleep(100 * time.Millisecond)
	}
	return sess.snapshot(), nil
}

// PollQR 查询扫码状态。（学习通由 chaoxing.go 的 PollQR 统一分发，智慧树走 pollZhsQR）
func pollZhsQR(id string) *QRSession {
	qrSessions.RLock()
	s := qrSessions.m[id]
	qrSessions.RUnlock()
	if s == nil {
		return nil
	}
	return s.snapshot()
}

func (s *Zhs) setSession(sess *QRSession, state, msg string) {
	sess.mu.Lock()
	sess.State, sess.Message = state, msg
	sess.mu.Unlock()
	if isQRTerminal(state) {
		sess.finish()
	}
}

// fetchQr 取二维码（可重试），图片写入 session 和档案 png。
func (s *Zhs) fetchQr(http *core.Http, sess *QRSession) (string, error) {
	r, err := http.Get(zhsPASSPORT+"/qrCodeLogin/getLoginQrImg", nil)
	if err != nil {
		return "", err
	}
	o := core.JObj(core.Parse(r.Body))
	token, img := core.JStr(o, "qrToken"), core.JStr(o, "img")
	if img == "" {
		short := r.Body
		if len(short) > 200 {
			short = short[:200]
		}
		return "", fmt.Errorf("二维码为空：%s", short)
	}
	sess.mu.Lock()
	sess.QR = img
	sess.mu.Unlock()
	png := filepath.Join(s.stateDir, "qrcode.png")
	_ = os.MkdirAll(filepath.Dir(png), 0755)
	if raw, err := base64.StdEncoding.DecodeString(img); err == nil {
		_ = os.WriteFile(png, raw, 0644)
	}
	return token, nil
}

func (s *Zhs) runLogin(sess *QRSession) {
	// 会话在进入后台前就已被清理时直接退出。
	select {
	case <-sess.Done():
		return
	default:
	}
	http := core.NewHttp()
	defer func() {
		if r := recover(); r != nil {
			s.setSession(sess, "failed", fmt.Sprint(r))
		}
	}()
	// 1) 访问登录页拿初始 cookie
	if _, err := http.Get(zhsPASSPORT+"/login?service="+zhsBASE+"/login/gologin", nil); err != nil {
		s.setSession(sess, "failed", err.Error())
		return
	}
	s.debug("info", "扫码登录：已获取初始会话")
	// 2) 拿二维码
	qrToken, err := s.fetchQr(http, sess)
	if err != nil {
		s.setSession(sess, "failed", err.Error())
		return
	}
	// 3) 轮询（status=2 过期时重取二维码，最多 5 次）
	scanned := false
	retries := 5
	for i := 0; i < 600; i++ {
		// 会话被清理/终态时及时退出，不再继续轮询。
		select {
		case <-sess.Done():
			return
		case <-time.After(500 * time.Millisecond):
		}
		r, err := http.Get(zhsPASSPORT+"/qrCodeLogin/getLoginQrInfo?qrToken="+qrToken, nil)
		if err != nil {
			continue
		}
		o := core.JObj(core.Parse(r.Body))
		switch core.JNum(o, "status", -1) {
		case -1: // 未扫描
		case 0:
			if !scanned {
				scanned = true
				s.setSession(sess, "scanned", "已扫码，请在手机确认")
			}
		case 1:
			once := core.JStr(o, "oncePassword")
			ticketURL := zhsPASSPORT + "/login?service=" + zhsBASE + "/login/gologin&pwd=" + esc(once)
			loginResp, err := http.GetFollowCookies(ticketURL, 10) // 换票必须手动跟随 302 并每步吸收 cookie
			if err != nil {
				s.setSession(sess, "failed", err.Error())
				return
			}
			if len(http.Cookies()) == 0 {
				s.setSession(sess, "failed", "登录后没有 cookie")
				return
			}
			s.debug("dim", fmt.Sprintf("换票 status=%d cookies=%d", loginResp.Status, len(http.Cookies())))
			s.saveCookies(http.Cookies())
			s.setSession(sess, "success", "登录成功")
			s.debug("ok", fmt.Sprintf("扫码登录成功：%s（%d 条 cookie）", sess.Slug, len(http.Cookies())))
			return
		case 2:
			if retries <= 0 {
				s.setSession(sess, "expired", "二维码过期重试次数已达上限")
				return
			}
			retries--
			s.debug("warn", fmt.Sprintf("二维码过期，重取（剩 %d 次）", retries))
			qrToken, err = s.fetchQr(http, sess)
			if err != nil {
				s.setSession(sess, "failed", err.Error())
				return
			}
			scanned = false
			s.setSession(sess, "waiting", "已刷新二维码")
		case 3:
			s.setSession(sess, "failed", "用户取消")
			return
		default:
			s.setSession(sess, "failed", "未知状态")
			return
		}
	}
	s.setSession(sess, "expired", "轮询超时")
}

// saveCookies 保存 cookies.json（数组格式）。
func (s *Zhs) saveCookies(cookies map[string]string) {
	path := s.cookiePath()
	_ = os.MkdirAll(filepath.Dir(path), 0755)
	arr := make([]map[string]string, 0, len(cookies))
	for k, v := range cookies {
		arr = append(arr, map[string]string{"name": k, "value": v, "domain": "zhihuishu.com", "path": "/"})
	}
	_ = os.WriteFile(path, []byte(core.Dump(arr)), 0644)
	s.reloadCookies()
}
