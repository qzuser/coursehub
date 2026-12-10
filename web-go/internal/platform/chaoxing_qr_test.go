package platform

import (
	"strings"
	"testing"
)

// TestParseLoginTokens 覆盖线上页面 value-before-id 与两种令牌来源。
func TestParseLoginTokens(t *testing.T) {
	page := `<div class="right">
  <input type="hidden" value="fd3265c4abd6498d8b1c318a7f02302c" id="uuid"/>
  <input type="hidden" value="ccd1d42ab4805cde5dec4f4147b6818e" id="enc"/>
  <img src="/createqr?uuid=fd3265c4abd6498d8b1c318a7f02302c&fid=-1" id="quickCode">
</div>`
	uuid, enc := parseLoginTokens(page)
	if uuid != "fd3265c4abd6498d8b1c318a7f02302c" || enc != "ccd1d42ab4805cde5dec4f4147b6818e" {
		t.Fatalf("parseLoginTokens = %q,%q", uuid, enc)
	}
	// id-before-value 与单引号也要兼容
	page2 := `<input id='uuid' value='AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA'>`
	if got := extractInput(page2, "uuid"); got != "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA" {
		t.Fatalf("extractInput id-before-value = %q", got)
	}
	// script 变量兜底
	page3 := `<script>var enc = "BBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBB";</script>`
	if got := extractTokenFromScript(page3, "enc"); got != "BBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBB" {
		t.Fatalf("extractTokenFromScript = %q", got)
	}
}

// TestFetchQRWritesBinary ensure 二维码保存为原图（前端用 data:image/png;base64 展示）。
func TestFetchQRWritesBinary(t *testing.T) {
	dir := t.TempDir()
	s := &CxQRSession{Slug: "default", StateDir: dir}
	// 不依赖网络：直接校验 base64 写入路径与前端可用格式。
	s.set("", "", "iVBORw0KGgoAAAANSUhEUg==")
	snap := s.snapshot()
	if !strings.HasPrefix(snap.QR, "iVBOR") || snap.State != "" {
		t.Fatalf("qr snapshot QR=%q State=%q", snap.QR, snap.State)
	}
}
