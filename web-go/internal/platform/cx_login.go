package platform

import (
	"bytes"
	"crypto/aes"
	"crypto/cipher"
	"encoding/base64"
	"fmt"
	"io"
	"net/http"
	"net/url"
	"os"
	"path/filepath"
	"regexp"
	"strings"
	"time"

	"coursehub/internal/core"
)

// ---------- 账密登录 ----------

// pkcs7 填充（AES 块 16 字节，等价 Java PKCS5Padding）。
func pkcs7Pad(raw []byte) []byte {
	pad := aes.BlockSize - len(raw)%aes.BlockSize
	return append(append([]byte{}, raw...), bytes.Repeat([]byte{byte(pad)}, pad)...)
}

// aesEncrypt 学习通 AES-128-CBC key=iv，输出 Base64。
func aesEncrypt(plain string) (string, error) {
	block, err := aes.NewCipher([]byte(aesKey))
	if err != nil {
		return "", err
	}
	padded := pkcs7Pad([]byte(plain))
	out := make([]byte, len(padded))
	cipher.NewCBCEncrypter(block, []byte(aesKey)).CryptBlocks(out, padded)
	return base64.StdEncoding.EncodeToString(out), nil
}

// LoginPassword 账密登录并保存 cookie。
func LoginPasswordRoot(root, slug, user, pass string) (bool, string) {
	if !core.ValidSlug(slug) {
		return false, "无效的档案名"
	}
	if strings.TrimSpace(user) == "" || strings.TrimSpace(pass) == "" {
		return false, "账号或密码为空"
	}
	uname, err := aesEncrypt(strings.TrimSpace(user))
	if err != nil {
		return false, "AES 加密失败：" + err.Error()
	}
	pwd, err := aesEncrypt(strings.TrimSpace(pass))
	if err != nil {
		return false, "AES 加密失败：" + err.Error()
	}
	body := "fid=-1&uname=" + url.QueryEscape(uname) + "&password=" + url.QueryEscape(pwd) +
		"&refer=https%3A%2F%2Fi.chaoxing.com&t=true&forbidotherlogin=0" +
		"&validate=&doubleFactorLogin=0&independentId=0"
	h := core.NewHttp()
	r, err := h.PostForm(passHost+"/fanyalogin", body, map[string]string{
		"Referer": passHost + "/login?fid=-1&newversion=true&refer=https%3A%2F%2Fi.chaoxing.com",
	})
	if err != nil {
		return false, err.Error()
	}
	o := core.JObj(core.Parse(r.Body))
	if !core.JBool(o["status"]) {
		return false, core.JStr(o, "msg2")
	}
	if err := saveCookiesForRoot(root, slug, h); err != nil {
		return true, "登录成功（cookie 保存失败：" + err.Error() + "）"
	}
	return true, "登录成功"
}

// ---------- 二维码登录 ----------

func (q *CxQRSession) set(state, message, qr string) {
	q.mu.Lock()
	if state != "" {
		q.State = state
	}
	if message != "" {
		q.Message = message
	}
	if qr != "" {
		q.QR = qr
	}
	terminal := isQRTerminal(q.State)
	q.mu.Unlock()
	if terminal {
		q.finish()
	}
}

func (q *CxQRSession) snapshot() CxQRSession {
	q.mu.RLock()
	defer q.mu.RUnlock()
	return CxQRSession{ID: q.ID, Slug: q.Slug, Platform: q.Platform, QR: q.QR, State: q.State, Message: q.Message, stateDir: q.stateDir}
}

// maxCxQRSessions 限制学习通二维码轮询会话数量。
const maxCxQRSessions = 32

// StartCxQR 发起学习通二维码登录，等待二维码就绪后返回会话。
func StartCxQRRoot(root, slug string) (*CxQRSession, error) {
	if !core.ValidSlug(slug) {
		return nil, fmt.Errorf("无效的档案名：%q", slug)
	}
	id := fmt.Sprintf("CXQ%d-%d", time.Now().UnixMilli(), cxQRSeq.Add(1))
	s := &CxQRSession{ID: id, Slug: slug, Platform: "chaoxing", State: "waiting", stateDir: stateFilePath(root, slug, "", ""), Created: time.Now(), done: make(chan struct{})}
	// 清理超过 10 分钟或已到终态的旧会话，并通知后台轮询退出。
	cutoff := time.Now().Add(-10 * time.Minute)
	var stale []interface{}
	cxQRSessions.Range(func(key, val interface{}) bool {
		old, ok := val.(*CxQRSession)
		if !ok {
			return true
		}
		old.mu.RLock()
		terminal := isQRTerminal(old.State)
		old.mu.RUnlock()
		if terminal || old.Created.Before(cutoff) {
			old.finish()
			stale = append(stale, key)
		}
		return true
	})
	for _, key := range stale {
		cxQRSessions.Delete(key)
	}
	// 达上限时淘汰最早创建的会话，避免长期运行堆积 goroutine。
	cxQRSessionsMu.Lock()
	defer cxQRSessionsMu.Unlock()
	for {
		var count int
		var oldestKey interface{}
		var oldest *CxQRSession
		cxQRSessions.Range(func(key, val interface{}) bool {
			count++
			old, ok := val.(*CxQRSession)
			if ok && (oldest == nil || old.Created.Before(oldest.Created)) {
				oldestKey, oldest = key, old
			}
			return true
		})
		if count < maxCxQRSessions || oldest == nil {
			break
		}
		oldest.finish()
		cxQRSessions.Delete(oldestKey)
	}
	cxQRSessions.Store(id, s)
	go runCXQR(s)
	for i := 0; i < 80; i++ {
		snap := s.snapshot()
		if snap.QR != "" || snap.State != "waiting" {
			break
		}
		time.Sleep(100 * time.Millisecond)
	}
	snap := s.snapshot()
	return &snap, nil
}

// PollCxQR 按 id 查询学习通二维码登录状态。
func PollCxQR(id string) *CxQRSession {
	v, ok := cxQRSessions.Load(id)
	if !ok {
		return nil
	}
	s, ok := v.(*CxQRSession)
	if !ok {
		return nil
	}
	snap := s.snapshot()
	return &snap
}

// PollQR 统一分发：CXQ 前缀为学习通，其余为智慧树，统一返回 *QRSession。
func PollQR(id string) *QRSession {
	if strings.HasPrefix(id, "CXQ") {
		if c := PollCxQR(id); c != nil {
			return &QRSession{ID: c.ID, Slug: c.Slug, Platform: c.Platform,
				QR: c.QR, State: c.State, Message: c.Message}
		}
		return nil
	}
	return pollZhsQR(id)
}

// extractInput 兼容 value/id 两种顺序。
func extractInput(page, field string) string {
	q := regexp.QuoteMeta(field)
	if m := regexp.MustCompile(`value="([^"]+)"\s+id="` + q + `"`).FindStringSubmatch(page); len(m) >= 2 {
		return m[1]
	}
	if m := regexp.MustCompile(`id="` + q + `"\s+value="([^"]+)"`).FindStringSubmatch(page); len(m) >= 2 {
		return m[1]
	}
	return ""
}

// fetchBytes 带登录 cookie 下载二维码原图（二进制）。
func fetchBytes(u, cookie string) ([]byte, error) {
	req, err := http.NewRequest("GET", u, nil)
	if err != nil {
		return nil, err
	}
	req.Header.Set("User-Agent", "Mozilla/5.0")
	if cookie != "" {
		req.Header.Set("Cookie", cookie)
	}
	client := &http.Client{Timeout: 30 * time.Second}
	resp, err := client.Do(req)
	if err != nil {
		return nil, err
	}
	defer resp.Body.Close()
	const maxQRBytes = 8 << 20
	b, err := io.ReadAll(io.LimitReader(resp.Body, maxQRBytes+1))
	if err != nil {
		return nil, err
	}
	if len(b) > maxQRBytes {
		return nil, fmt.Errorf("二维码响应超过 %d 字节上限", maxQRBytes)
	}
	return b, nil
}

func fetchQR(h *core.Http, s *CxQRSession, uuid string) error {
	u := passHost + "/createqr?uuid=" + url.QueryEscape(uuid) + "&fid=-1"
	b, err := fetchBytes(u, h.CookieHeader())
	if err != nil {
		return err
	}
	snapshot := s.snapshot()
	path := filepath.Join(snapshot.stateDir, "qrcode_cx.png")
	if err := os.MkdirAll(filepath.Dir(path), 0755); err == nil {
		_ = os.WriteFile(path, b, 0644)
	}
	s.set("", "", base64.StdEncoding.EncodeToString(b))
	return nil
}

// runCXQR 登录页取 uuid+enc → 二维码 → 轮询 getauthstatus/v2。
func runCXQR(s *CxQRSession) {
	select {
	case <-s.Done():
		return
	default:
	}
	h := core.NewHttp()
	snapshot := s.snapshot()
	stateDir := snapshot.stateDir
	defer func() {
		if r := recover(); r != nil {
			s.set("failed", fmt.Sprint(r), "")
		}
	}()
	page, err := h.Get(passHost+"/login?fid=-1&newversion=true&refer=https%3A%2F%2Fi.chaoxing.com", nil)
	if err != nil {
		s.set("failed", err.Error(), "")
		return
	}
	uuid := extractInput(page.Body, "uuid")
	encVal := extractInput(page.Body, "enc")
	if uuid == "" || encVal == "" {
		s.set("failed", "无法获取登录令牌", "")
		return
	}
	if err := fetchQR(h, s, uuid); err != nil {
		s.set("failed", err.Error(), "")
		return
	}
	for i := 0; i < 50; i++ {
		select {
		case <-s.Done():
			return
		case <-time.After(3 * time.Second):
		}
		form := "enc=" + url.QueryEscape(encVal) + "&uuid=" + url.QueryEscape(uuid) +
			"&doubleFactorLogin=0&forbidotherlogin=0"
		r, err := h.PostForm(passHost+"/getauthstatus/v2", form,
			map[string]string{"Referer": passHost + "/login"})
		if err != nil {
			continue
		}
		// 真实响应：status/type/nickname 都在顶层，没有 data 包装（登录页 JS 用 data.status/data.type）
		d := core.JObj(core.Parse(r.Body))
		if core.JBool(d["status"]) {
			// 扫码确认后主动访问业务域，让服务端种全 vc3/uf 等鉴权 cookie
			if redirect := core.JStr(d, "url"); redirect != "" {
				_, _ = h.Get(redirect, nil)
			}
			_, _ = h.Get("https://i.chaoxing.com/", nil)
			if err := saveCookiesToStateDir(stateDir, h); err != nil {
				s.set("failed", "cookie 保存失败："+err.Error(), "")
				return
			}
			s.set("success", "登录成功", "")
			return
		}
		switch core.JNum(d, "type", 0) {
		case 4:
			s.set("scanned", "已扫码，请在手机确认", "")
		case 6:
			s.set("expired", "已取消", "")
			return
		case 7:
			s.set("", core.JStr(d, "mes"), "")
		case 2:
			rr, err := h.PostForm(passHost+"/refreshQRCode", "", nil)
			if err != nil {
				continue
			}
			ro := core.JObj(core.Parse(rr.Body))
			uuid, encVal = core.JStr(ro, "uuid"), core.JStr(ro, "enc")
			if uuid == "" {
				s.set("expired", "二维码失效", "")
				return
			}
			if err := fetchQR(h, s, uuid); err != nil {
				s.set("failed", err.Error(), "")
				return
			}
			s.set("waiting", "已刷新二维码", "")
		}
	}
	s.set("expired", "二维码超时", "")
}
