package platform

import (
	"crypto/aes"
	"crypto/cipher"
	"encoding/base64"
	"fmt"
	"strconv"
	"strings"
)

// 智慧树 AES-128-CBC 加密（对应 Java core/Aes.java）：PKCS7 → CBC → base64。
type AesCipher struct {
	key []byte
	iv  []byte
}

func NewAes(key, iv string) *AesCipher {
	return &AesCipher{key: []byte(key), iv: []byte(iv)}
}

func (c *AesCipher) Encrypt(plain string) (string, error) {
	block, err := aes.NewCipher(c.key)
	if err != nil {
		return "", err
	}
	pad := aes.BlockSize - len(plain)%aes.BlockSize
	padded := plain + strings.Repeat(string(rune(pad)), pad)
	out := make([]byte, len(padded))
	cipher.NewCBCEncrypter(block, c.iv).CryptBlocks(out, []byte(padded))
	return base64.StdEncoding.EncodeToString(out), nil
}

// EvEncode 把 data 用 ';' 连成串，逐字符 XOR 循环 key，hex 取末 4 位拼接。
type EvEncode struct {
	key string
	ki  int
}

func NewEvEncode(key string) *EvEncode { return &EvEncode{key: key} }

func (e *EvEncode) Encode(data []interface{}) string {
	e.ki = 0
	parts := make([]string, 0, len(data))
	for _, v := range data {
		switch x := v.(type) {
		case string:
			parts = append(parts, x)
		case int:
			parts = append(parts, strconv.Itoa(x))
		case int64:
			parts = append(parts, strconv.FormatInt(x, 10))
		case float64:
			parts = append(parts, strconv.FormatFloat(x, 'f', -1, 64))
		default:
			parts = append(parts, fmt.Sprint(v))
		}
	}
	s := strings.Join(parts, ";")
	var sb strings.Builder
	for _, r := range s {
		kc := rune(e.key[e.ki%len(e.key)])
		e.ki++
		hex := fmt.Sprintf("%02x", r^kc)
		if len(hex) > 4 {
			hex = hex[len(hex)-4:]
		}
		sb.WriteString(hex)
	}
	return sb.String()
}

// WatchPoint 心跳序列：初始 [0,1]；add(end) 从 last 到 end 每 2 秒一个 gen(i)=i/5+2。
type WatchPoint struct {
	pts  []int
	last int
}

func NewWatchPoint() *WatchPoint        { return &WatchPoint{pts: []int{0, 1}, last: 1} }
func NewWatchPointInit(init int) *WatchPoint {
	if init <= 0 {
		init = 1
	}
	return &WatchPoint{pts: []int{0, 1}, last: init}
}

func (w *WatchPoint) Add(end int) { w.AddRange(end, w.last) }

func (w *WatchPoint) AddRange(end, start int) {
	s := start
	if s <= 0 {
		s = w.last
	}
	for i := s; i <= end; i += 2 {
		w.pts = append(w.pts, i/5+2)
	}
	w.last = end
}

func (w *WatchPoint) Reset() { w.pts = []int{0, 1}; w.last = 1 }

func (w *WatchPoint) Get() string {
	parts := make([]string, 0, len(w.pts))
	for _, p := range w.pts {
		parts = append(parts, strconv.Itoa(p))
	}
	return strings.Join(parts, ",")
}
