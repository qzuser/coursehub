package core

import (
	"fmt"
	"io"
	"net/http"
	"net/url"
	"strings"
	"time"
)

// maxRespBody 上游响应体上限，超过视为异常，避免无限读取打爆内存。
const maxRespBody = 8 << 20

// UA 统一请求标识。
const UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

// Resp HTTP 响应。
type Resp struct {
	Status  int
	Body    string
	Headers http.Header
}

func (r Resp) OK() bool { return r.Status >= 200 && r.Status < 300 }

// Http 轻量客户端：内置 cookie jar（无域隔离，全量 cookie 发所有请求，对齐 Java）。
type Http struct {
	client  *http.Client
	noRed   *http.Client
	cookies map[string]string
}

func NewHttp() *Http {
	tr := &http.Transport{MaxIdleConns: 20, IdleConnTimeout: 30 * time.Second}
	return &Http{
		client: &http.Client{Transport: tr, Timeout: 30 * time.Second},
		noRed: &http.Client{Transport: tr, Timeout: 30 * time.Second,
			CheckRedirect: func(req *http.Request, via []*http.Request) error { return http.ErrUseLastResponse }},
		cookies: map[string]string{},
	}
}

func (h *Http) SetCookie(k, v string)      { h.cookies[k] = v }
func (h *Http) Cookie(k string) string     { return h.cookies[k] }
func (h *Http) Cookies() map[string]string { return h.cookies }

func (h *Http) CookieHeader() string {
	parts := make([]string, 0, len(h.cookies))
	for k, v := range h.cookies {
		parts = append(parts, k+"="+v)
	}
	return strings.Join(parts, "; ")
}

// LoadCookies 从 cookies.json 数组字符串加载。
func (h *Http) LoadCookies(jsonStr string) {
	for _, o := range JArr(Parse(jsonStr)) {
		m := JObj(o)
		n, v := JStr(m, "name"), JStr(m, "value")
		if n != "" {
			h.cookies[n] = v
		}
	}
}

func (h *Http) absorb(resp *http.Response) {
	for _, sc := range resp.Header.Values("Set-Cookie") {
		first := strings.SplitN(sc, ";", 2)[0]
		if i := strings.Index(first, "="); i > 0 {
			h.cookies[strings.TrimSpace(first[:i])] = strings.TrimSpace(first[i+1:])
		}
	}
}

func (h *Http) do(client *http.Client, method, u, body, ctype string, extra map[string]string) (Resp, error) {
	var r io.Reader
	if body != "" {
		r = strings.NewReader(body)
	}
	req, err := http.NewRequest(method, u, r)
	if err != nil {
		return Resp{}, err
	}
	req.Header.Set("User-Agent", UA)
	if ctype != "" {
		req.Header.Set("Content-Type", ctype)
	}
	if ck := h.CookieHeader(); ck != "" {
		req.Header.Set("Cookie", ck)
	}
	for k, v := range extra {
		req.Header.Set(k, v)
	}
	resp, err := client.Do(req)
	if err != nil {
		return Resp{}, err
	}
	defer resp.Body.Close()
	h.absorb(resp)
	b, err := io.ReadAll(io.LimitReader(resp.Body, maxRespBody+1))
	if err != nil {
		return Resp{}, err
	}
	if len(b) > maxRespBody {
		return Resp{}, fmt.Errorf("响应体超过 %d 字节上限", maxRespBody)
	}
	return Resp{resp.StatusCode, string(b), resp.Header}, nil
}

func (h *Http) Get(u string, extra map[string]string) (Resp, error) {
	return h.do(h.client, "GET", u, "", "", extra)
}
func (h *Http) GetNoRedirect(u string) (Resp, error) {
	return h.do(h.noRed, "GET", u, "", "", nil)
}
func (h *Http) PostForm(u, body string, extra map[string]string) (Resp, error) {
	return h.do(h.client, "POST", u, body, "application/x-www-form-urlencoded;charset=UTF-8", extra)
}
func (h *Http) PostJSON(u, body string, extra map[string]string) (Resp, error) {
	return h.do(h.client, "POST", u, body, "application/json;charset=UTF-8", extra)
}

func (h *Http) Location(r Resp) string { return r.Headers.Get("Location") }

// GetFollowCookies 手动跟随重定向，每步吸收 cookie（CAS 换票链）。
func (h *Http) GetFollowCookies(u string, max int) (Resp, error) {
	cur := u
	for i := 0; i < max; i++ {
		resp, err := h.GetNoRedirect(cur)
		if err != nil {
			return resp, err
		}
		if resp.Status >= 300 && resp.Status < 400 {
			loc := h.Location(resp)
			if loc != "" {
				if strings.HasPrefix(loc, "http") {
					cur = loc
				} else {
					base, _ := url.Parse(cur)
					ref, _ := url.Parse(loc)
					cur = base.ResolveReference(ref).String()
				}
				continue
			}
		}
		return resp, nil
	}
	return Resp{0, "重定向次数过多", nil}, nil
}
