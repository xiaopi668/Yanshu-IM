package main

import (
	"encoding/base64"
	"encoding/json"
	"strings"
	"testing"
	"time"

	"im/internal/siteconf"
)

// makePowChallenge 生成挑战 -> 客户端解 -> verifyPowSolution 验：纯函数闭环。
func TestPowChallengeVerify(t *testing.T) {
	secret := []byte("test-secret")
	now := time.Unix(1_800_000_000, 0)
	salt, challenge, sig := makePowChallenge(secret, now, 4321)

	encode := func(s powSolution) string {
		raw, err := json.Marshal(s)
		if err != nil {
			t.Fatalf("marshal: %v", err)
		}
		return base64.RawURLEncoding.EncodeToString(raw)
	}
	good := powSolution{Salt: salt, Challenge: challenge, Signature: sig, Number: 4321}
	got, err := verifyPowSolution(secret, encode(good), now.Add(time.Minute))
	if err != nil {
		t.Fatalf("正确解应通过: %v", err)
	}
	if got != challenge {
		t.Fatalf("返回 challenge 不对: %s", got)
	}

	// 过期（窗口 5 分钟）
	if _, err := verifyPowSolution(secret, encode(good), now.Add(6*time.Minute)); err == nil {
		t.Fatal("过期挑战应被拒")
	}
	// 解错
	wrong := good
	wrong.Number = 4322
	if _, err := verifyPowSolution(secret, encode(wrong), now); err == nil {
		t.Fatal("错误的 number 应被拒")
	}
	// 签名被改
	badSig := good
	badSig.Signature = strings.Repeat("0", 64)
	if _, err := verifyPowSolution(secret, encode(badSig), now); err == nil {
		t.Fatal("错误签名应被拒")
	}
	// 换一把密钥
	if _, err := verifyPowSolution([]byte("other-secret"), encode(good), now); err == nil {
		t.Fatal("换 secret 后签名应失效")
	}
	// 空 token
	if _, err := verifyPowSolution(secret, "", now); err == nil {
		t.Fatal("空 token 应被拒")
	}
	// 垃圾 token
	if _, err := verifyPowSolution(secret, "not-a-token", now); err == nil {
		t.Fatal("垃圾 token 应被拒")
	}
}

func TestHumanMode(t *testing.T) {
	cases := []struct {
		human string
		ts    bool
		want  string
	}{
		{"", false, "none"},
		{"", true, "turnstile"},
		{"pow", false, "pow"},
		{"turnstile", false, "turnstile"},
		{"none", true, "none"},
	}
	for _, c := range cases {
		conf := siteconf.Conf{HumanCheck: c.human, TurnstileEnabled: c.ts}
		if got := humanMode(conf); got != c.want {
			t.Errorf("humanMode(%q,%v) = %q, want %q", c.human, c.ts, got, c.want)
		}
	}
}
