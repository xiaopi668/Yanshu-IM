package main

// 人机验证方式与内建工作量证明（PoW）挑战。
//
// 站点的人机验证有三种状态（site_config.human_check）：
//   - none：关闭
//   - turnstile：Cloudflare Turnstile（需要 site key/secret，浏览器里跑组件）
//   - pow：内建工作量证明（自托管，不需要第三方、不需要 WebView，原生端也能自动完成）
//
// PoW 协议（Altcha 风格、完全自实现）：
//   GET /v1/human/challenge -> {algorithm, challenge, salt, signature, maxnumber, expires_in}
//     salt = 随机串 + "." + 签发时间戳
//     challenge = SHA256(salt + number)，number 是服务端随机选的（客户端不知道）
//     signature = HMAC-SHA256(powKey, challenge + "." + salt)
//   客户端遍历 number ∈ [0, maxnumber] 找到 SHA256(salt + number) == challenge，
//   把 base64url(JSON{salt, challenge, signature, number}) 作为 turnstile_token 提交；
//   服务端校验时间窗、签名、哈希，并保证同一个 challenge 只能用一次（Redis）。

import (
	"context"
	"crypto/hmac"
	"crypto/rand"
	"crypto/sha256"
	"encoding/base64"
	"encoding/binary"
	"encoding/hex"
	"encoding/json"
	"errors"
	"net/http"
	"strconv"
	"strings"
	"time"

	"im/internal/siteconf"
)

const (
	// powMaxNumber 解空间上限：期望约 5 万次哈希，桌面/手机端约 0.2~1s；
	// 对脚本批量刷量的成本明显，又不至于把低端机卡住。
	powMaxNumber = 100_000
	// powTTL 挑战有效期（salt 里带时间戳，按它判断过期）
	powTTL = 5 * time.Minute
)

// humanMode 当前站点的人机验证方式：none / turnstile / pow
func humanMode(c siteconf.Conf) string {
	if c.HumanCheck == "" {
		if c.TurnstileEnabled {
			return "turnstile"
		}
		return "none"
	}
	return c.HumanCheck
}

// powSecret 从 JWT 密钥派生 PoW 签名密钥（HMAC）。
// 不新增一个必填密钥：JWT 密钥已经是每个部署唯一的随机串；换密钥时旧挑战自然失效
// （它们本来就 5 分钟过期）。
func (a *apiv1) powSecret() []byte {
	mac := hmac.New(sha256.New, []byte(a.cfg.JWTSecret))
	mac.Write([]byte("im-pow-v1"))
	return mac.Sum(nil)
}

func sha256Hex(s string) string {
	sum := sha256.Sum256([]byte(s))
	return hex.EncodeToString(sum[:])
}

func signPow(secret []byte, challenge, salt string) string {
	mac := hmac.New(sha256.New, secret)
	mac.Write([]byte(challenge + "." + salt))
	return hex.EncodeToString(mac.Sum(nil))
}

// makePowChallenge 生成一组挑战（纯函数，单测直接用）。
func makePowChallenge(secret []byte, now time.Time, target int) (salt, challenge, signature string) {
	salt = randHex(12) + "." + strconv.FormatInt(now.Unix(), 10)
	challenge = sha256Hex(salt + strconv.Itoa(target))
	signature = signPow(secret, challenge, salt)
	return
}

// randInt 返回 [0, max) 的随机整数（crypto/rand）。
func randInt(max int) int {
	var b [4]byte
	_, _ = rand.Read(b[:])
	if max <= 0 {
		return 0
	}
	return int(binary.BigEndian.Uint32(b[:])) % max
}

// humanChallenge GET /v1/human/challenge
func (a *apiv1) humanChallenge(w http.ResponseWriter, r *http.Request) {
	c := a.siteConf()
	if humanMode(c) != "pow" {
		fail(w, 404, errors.New("本站未启用内建人机验证"))
		return
	}
	// 与登录同量级的限流：挑战生成很便宜，但也不该能无限刷 Redis/CPU
	limit := a.cfg.AuthRateLimit * 2
	if limit > 0 && limit < 2 {
		limit = 2
	}
	if err := a.rateLimit(r, "human-challenge", limit, 5*time.Minute); err != nil {
		fail(w, 429, err)
		return
	}
	salt, challenge, sig := makePowChallenge(a.powSecret(), time.Now(), 1+randInt(powMaxNumber))
	writeJSON(w, 200, map[string]any{
		"algorithm":  "SHA-256",
		"challenge":  challenge,
		"salt":       salt,
		"signature":  sig,
		"maxnumber":  powMaxNumber,
		"expires_in": int(powTTL / time.Second),
	})
}

type powSolution struct {
	Salt      string `json:"salt"`
	Challenge string `json:"challenge"`
	Signature string `json:"signature"`
	Number    int    `json:"number"`
}

// verifyPowSolution 校验一份 PoW 解，返回 challenge（用于一次性标记）。纯函数，方便单测。
func verifyPowSolution(secret []byte, token string, now time.Time) (string, error) {
	bad := errors.New("人机验证失败，请重试")
	token = strings.TrimSpace(token)
	if token == "" {
		return "", errors.New("请完成人机验证")
	}
	raw, err := base64.RawURLEncoding.DecodeString(token)
	if err != nil {
		// 容忍带填充的 base64url
		raw, err = base64.URLEncoding.DecodeString(token)
	}
	if err != nil {
		return "", bad
	}
	var s powSolution
	if err := json.Unmarshal(raw, &s); err != nil {
		return "", bad
	}
	i := strings.LastIndex(s.Salt, ".")
	if i <= 0 {
		return "", bad
	}
	ts, err := strconv.ParseInt(s.Salt[i+1:], 10, 64)
	if err != nil {
		return "", bad
	}
	issued := time.Unix(ts, 0)
	if now.Sub(issued) > powTTL || issued.After(now.Add(10*time.Second)) {
		return "", errors.New("人机验证已过期，请重试")
	}
	if !hmac.Equal([]byte(signPow(secret, s.Challenge, s.Salt)), []byte(strings.ToLower(s.Signature))) {
		return "", bad
	}
	if s.Number < 0 || s.Number > powMaxNumber {
		return "", bad
	}
	if sha256Hex(s.Salt+strconv.Itoa(s.Number)) != strings.ToLower(s.Challenge) {
		return "", bad
	}
	return strings.ToLower(s.Challenge), nil
}

// verifyPow 校验 PoW 解并保证同一个 challenge 只用一次。
func (a *apiv1) verifyPow(token string) error {
	challenge, err := verifyPowSolution(a.powSecret(), token, time.Now())
	if err != nil {
		return err
	}
	if a.rdb != nil {
		used, rerr := a.rdb.SetNX(context.Background(), "im:pow:used:"+challenge, "1", powTTL).Result()
		if rerr == nil && !used {
			return errors.New("人机验证已使用，请重新验证")
		}
	}
	return nil
}

// checkHuman 按站点配置的人机验证方式校验 token（none 时直接通过）。
func (a *apiv1) checkHuman(c siteconf.Conf, token, ip string) error {
	switch humanMode(c) {
	case "turnstile":
		return siteconf.VerifyTurnstile(c.TurnstileSecretKey, token, ip)
	case "pow":
		return a.verifyPow(token)
	default:
		return nil
	}
}
