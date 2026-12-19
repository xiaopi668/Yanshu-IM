package siteconf

import "testing"

// 人机验证方式规范化：新字段 human_check 优先；老库只有 turnstile_enabled 时按旧语义回退。
func TestNormalizeHumanCheck(t *testing.T) {
	cases := []struct {
		v    string
		tsOn bool
		want string
	}{
		{"pow", false, "pow"},
		{"turnstile", false, "turnstile"},
		{"none", true, "none"},
		{"", true, "turnstile"},
		{"", false, "none"},
		{"off", false, "none"},
		{"bogus", false, "none"},
	}
	for _, c := range cases {
		if got := normalizeHumanCheck(c.v, c.tsOn); got != c.want {
			t.Errorf("normalizeHumanCheck(%q,%v) = %q, want %q", c.v, c.tsOn, got, c.want)
		}
	}
}
