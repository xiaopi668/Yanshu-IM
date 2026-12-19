package main

import (
	"bytes"
	"strings"
	"testing"
)

// 原生端人机验证的会话 id 格式校验：只接受 32 位小写十六进制（16 字节随机数）。
func TestValidTurnstileID(t *testing.T) {
	ok := map[string]bool{
		"0123456789abcdef0123456789abcdef": true,
		"0123456789ABCDEF0123456789ABCDEF": false,
		"0123456789abcdef":                 false,
		"":                                 false,
		"0123456789abcdef0123456789abcdeg": false,
		"0123456789abcdef0123456789abcde/": false,
	}
	for id, want := range ok {
		if got := validTurnstileID(id); got != want {
			t.Errorf("validTurnstileID(%q) = %v, want %v", id, got, want)
		}
	}
}

// 验证页必须渲染出 Turnstile 脚本与 data-* 属性；站点密钥里的特殊字符要被转义，
// 不能作为 HTML 属性注入。
func TestTurnstilePageTemplate(t *testing.T) {
	var buf bytes.Buffer
	data := map[string]string{
		"ID":      "0123456789abcdef0123456789abcdef",
		"SiteKey": "0x4AAAAAAAtest",
	}
	if err := turnstilePageTmpl.Execute(&buf, data); err != nil {
		t.Fatalf("渲染验证页失败: %v", err)
	}
	page := buf.String()
	for _, want := range []string{
		"https://challenges.cloudflare.com/turnstile/v0/api.js",
		"data-id=\"0123456789abcdef0123456789abcdef\"",
		"data-sitekey=\"0x4AAAAAAAtest\"",
		"/v1/turnstile/verify?id=",
	} {
		if !strings.Contains(page, want) {
			t.Errorf("验证页缺少 %q", want)
		}
	}

	// 注入：site key 里带引号与标签时，HTML 属性上下文必须转义
	var evil bytes.Buffer
	_ = turnstilePageTmpl.Execute(&evil, map[string]string{
		"ID":      "0123456789abcdef0123456789abcdef",
		"SiteKey": "\"><script>alert(1)</script>",
	})
	if strings.Contains(evil.String(), "<script>alert(1)") {
		t.Fatal("site key 未转义就被拼进了页面")
	}
}

func TestTurnstileMessageTemplate(t *testing.T) {
	var buf bytes.Buffer
	if err := turnstileMessageTmpl.Execute(&buf, map[string]string{
		"Title": "雁书 · 人机验证",
		"Text":  "验证会话已过期或不存在",
	}); err != nil {
		t.Fatalf("渲染提示页失败: %v", err)
	}
	s := buf.String()
	if !strings.Contains(s, "验证会话已过期或不存在") {
		t.Fatal("提示页缺少正文")
	}
}
