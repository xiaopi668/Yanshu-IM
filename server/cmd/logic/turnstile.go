package main

// 原生端（Android / 桌面）的人机验证：托管验证页 + 会话轮询。
//
// 背景：Turnstile 小组件是一段跑在浏览器里的 JS 挑战，原生客户端没有 DOM。
// Cloudflare 官方的移动方案是 WebView；但桌面 Compose 没有内置浏览器
// （塞 JCEF 要带一百多 MB 的 Chromium），Android 上又要一路把 Activity 传进共用层。
// 因此原生端改成「托管验证页 + 轮询」：
//
//   1. POST /v1/turnstile/session          建会话，返回 id 与验证页地址
//   2. GET  /v1/turnstile/verify?id=...    用系统浏览器打开；页面在站点同源下渲染 Turnstile
//   3. POST /v1/turnstile/verify?id=...    页面拿到 token 后回传 -> 存 Redis（5 分钟）
//   4. GET  /v1/turnstile/session/{id}     客户端轮询；ready 时一次性取走 token
//
// 令牌本身仍然只由 Cloudflare 签发、由原有的 siteverify（checkTurnstile）校验，
// 这里只是换了「token 怎么从浏览器送到客户端」的通道，登录/注册接口无需改动。

import (
	"encoding/json"
	"errors"
	"html/template"
	"log"
	"net/http"
	"net/url"
	"strings"
	"time"

	"github.com/redis/go-redis/v9"
)

const (
	// tsSessionTTL：会话最长存活 10 分钟（用户打开浏览器、慢慢完成验证也够）
	tsSessionTTL = 10 * time.Minute
	// tsTokenTTL：Turnstile token 本身 5 分钟过期；客户端取走之前保鲜
	tsTokenTTL = 5 * time.Minute
)

func tsSessionKey(id string) string { return "im:ts:sess:" + id }
func tsTokenKey(id string) string   { return "im:ts:tok:" + id }

// validTurnstileID 会话 id 是 16 字节随机数的 hex（32 位小写十六进制）。
// 校验格式既是为了防拼错，也避免拿任意字符串当 Redis key 去探查。
func validTurnstileID(id string) bool {
	if len(id) != 32 {
		return false
	}
	for i := 0; i < len(id); i++ {
		c := id[i]
		if !(c >= '0' && c <= '9' || c >= 'a' && c <= 'f') {
			return false
		}
	}
	return true
}

func writeTurnstilePage(w http.ResponseWriter, status int, tpl *template.Template, data any) {
	w.Header().Set("Content-Type", "text/html; charset=utf-8")
	w.Header().Set("Cache-Control", "no-store")
	w.WriteHeader(status)
	if err := tpl.Execute(w, data); err != nil {
		log.Printf("[turnstile] 渲染验证页失败: %v", err)
	}
}

// turnstileSession POST /v1/turnstile/session —— 原生端建一次人机验证会话
func (a *apiv1) turnstileSession(w http.ResponseWriter, r *http.Request) {
	c := a.siteConf()
	if !c.TurnstileEnabled || strings.TrimSpace(c.TurnstileSiteKey) == "" {
		fail(w, 403, errors.New("本站未开启人机验证"))
		return
	}
	// 与登录同量级的限流：会话创建会写 Redis，不能让它变成无限写入的入口
	if err := a.rateLimit(r, "turnstile-session", a.cfg.AuthRateLimit, 10*time.Minute); err != nil {
		fail(w, 429, err)
		return
	}
	id := randHex(16)
	if err := a.rdb.Set(r.Context(), tsSessionKey(id), "1", tsSessionTTL).Err(); err != nil {
		fail(w, 503, errors.New("保存人机验证会话失败，请稍后重试"))
		return
	}
	writeJSON(w, 200, map[string]any{
		"id":         id,
		"verify_url": a.baseURL(r) + "/v1/turnstile/verify?id=" + url.QueryEscape(id),
		"expires_in": int(tsSessionTTL / time.Second),
	})
}

// turnstileVerifyPage GET /v1/turnstile/verify?id=... —— 浏览器里打开的验证页
//
// 页面与站点同源（site key 的域名校验才能过），加载 challenges.cloudflare.com 的 api.js，
// 验证成功把 token POST 回本服务的 verify 接口（见 turnstileVerifySubmit）。
func (a *apiv1) turnstileVerifyPage(w http.ResponseWriter, r *http.Request) {
	c := a.siteConf()
	if !c.TurnstileEnabled || strings.TrimSpace(c.TurnstileSiteKey) == "" {
		writeTurnstilePage(w, 403, turnstileMessageTmpl, map[string]string{
			"Title": "雁书 · 人机验证",
			"Text":  "本站未开启人机验证。",
		})
		return
	}
	id := strings.TrimSpace(r.URL.Query().Get("id"))
	exists := int64(0)
	if validTurnstileID(id) {
		if n, err := a.rdb.Exists(r.Context(), tsSessionKey(id)).Result(); err == nil {
			exists = n
		}
	}
	if exists == 0 {
		writeTurnstilePage(w, 410, turnstileMessageTmpl, map[string]string{
			"Title": "雁书 · 人机验证",
			"Text":  "验证会话已过期或不存在，请回到雁书客户端重新发起登录。",
		})
		return
	}
	writeTurnstilePage(w, 200, turnstilePageTmpl, map[string]string{
		"ID":      id,
		"SiteKey": c.TurnstileSiteKey,
	})
}

// turnstileVerifySubmit POST /v1/turnstile/verify?id=... —— 验证页回传 token
//
// 这里不调用 siteverify：token 是否有效，由登录/注册时原有的 checkTurnstile 校验；
// 本接口只负责把页面拿到的 token 交给正在轮询的客户端（存 Redis，一次性取出）。
func (a *apiv1) turnstileVerifySubmit(w http.ResponseWriter, r *http.Request) {
	id := strings.TrimSpace(r.URL.Query().Get("id"))
	if !validTurnstileID(id) {
		fail(w, 400, errors.New("会话 id 非法"))
		return
	}
	n, err := a.rdb.Exists(r.Context(), tsSessionKey(id)).Result()
	if err != nil {
		fail(w, 503, errors.New("人机验证服务暂不可用，请稍后重试"))
		return
	}
	if n == 0 {
		fail(w, 410, errors.New("验证会话已过期，请回到应用重新发起"))
		return
	}
	var req struct {
		Token string `json:"token"`
	}
	if err := json.NewDecoder(r.Body).Decode(&req); err != nil {
		fail(w, 400, err)
		return
	}
	tok := strings.TrimSpace(req.Token)
	if tok == "" || len(tok) > 4096 {
		fail(w, 400, errors.New("验证令牌无效"))
		return
	}
	if err := a.rdb.Set(r.Context(), tsTokenKey(id), tok, tsTokenTTL).Err(); err != nil {
		fail(w, 503, errors.New("保存人机验证结果失败，请稍后重试"))
		return
	}
	writeJSON(w, 200, map[string]any{"ok": true})
}

// turnstileSessionStatus GET /v1/turnstile/session/{id} —— 客户端轮询
//
// pending = 用户还在浏览器里；ready = 带着 token 返回（读走即删，只给一次）；
// expired = 会话不存在（超时或被取走）。不设限流：轮询 1.5s 一次，
// 正常的 AuthRateLimit（每 5 分钟 60 次）会被轮询自己打满；id 是 128 位随机，猜不到。
func (a *apiv1) turnstileSessionStatus(w http.ResponseWriter, r *http.Request) {
	id := r.PathValue("id")
	if !validTurnstileID(id) {
		fail(w, 400, errors.New("会话 id 非法"))
		return
	}
	ctx := r.Context()
	tok, terr := a.rdb.Get(ctx, tsTokenKey(id)).Result()
	if terr == nil && tok != "" {
		// 一次性取出：读走即删。token 本身在 Cloudflare 那边也是一次性的；
		// 再读一次只会拿到 expired，逼客户端重新走一轮验证。
		a.rdb.Del(ctx, tsTokenKey(id), tsSessionKey(id))
		writeJSON(w, 200, map[string]any{"status": "ready", "token": tok})
		return
	}
	if terr != nil && !errors.Is(terr, redis.Nil) {
		fail(w, 503, errors.New("查询人机验证状态失败，请稍后重试"))
		return
	}
	n, eerr := a.rdb.Exists(ctx, tsSessionKey(id)).Result()
	if eerr != nil {
		fail(w, 503, errors.New("查询人机验证状态失败，请稍后重试"))
		return
	}
	if n > 0 {
		writeJSON(w, 200, map[string]any{"status": "pending"})
		return
	}
	writeJSON(w, 200, map[string]any{"status": "expired"})
}

// ---------- 页面模板 ----------

var turnstilePageTmpl = template.Must(template.New("turnstile").Parse(turnstilePageHTML))
var turnstileMessageTmpl = template.Must(template.New("turnstileMsg").Parse(turnstileMessageHTML))

// turnstilePageHTML 验证页。id / siteKey 放在 data-* 属性上由 JS 用 getAttribute 读，
// 不直接拼进脚本 —— html/template 会按 HTML 属性上下文转义，省去 JS 字符串转义的心智负担。
const turnstilePageHTML = `<!doctype html>
<html lang="zh-CN"><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1">
<title>雁书 · 人机验证</title>
<style>
body{font-family:system-ui,-apple-system,"PingFang SC","Microsoft YaHei",sans-serif;background:#f5f6f8;display:flex;align-items:center;justify-content:center;min-height:100vh;margin:0}
.card{background:#fff;border-radius:12px;padding:32px;max-width:420px;width:92%;box-shadow:0 2px 12px rgba(0,0,0,.08);box-sizing:border-box}
h1{font-size:18px;margin:0 0 12px}
.hint{color:#555;font-size:14px;line-height:1.7;margin:8px 0}
.ok{color:#2e7d32;font-weight:600}
.err{color:#c62828}
</style></head><body><div class="card">
<h1>雁书 · 人机验证</h1>
<p class="hint" id="hint">请完成下方验证，完成后回到雁书客户端继续登录。</p>
<div id="ts" data-id="{{.ID}}" data-sitekey="{{.SiteKey}}" style="display:flex;justify-content:center;min-height:65px"></div>
<p class="hint" id="tip"></p>
</div>
<script src="https://challenges.cloudflare.com/turnstile/v0/api.js?render=explicit" async defer></script>
<script>
(function () {
  var el = document.getElementById("ts");
  var hint = document.getElementById("hint"), tip = document.getElementById("tip");
  var rendered = false;
  function boot() {
    if (rendered) return;
    if (!window.turnstile) { setTimeout(boot, 150); return; }
    rendered = true;
    window.turnstile.render(el, {
      sitekey: el.getAttribute("data-sitekey"),
      callback: function (token) {
        hint.textContent = "正在提交验证结果…";
        hint.className = "hint";
        fetch("/v1/turnstile/verify?id=" + encodeURIComponent(el.getAttribute("data-id")), {
          method: "POST",
          headers: {"Content-Type": "application/json"},
          body: JSON.stringify({token: token})
        }).then(function (resp) {
          if (!resp.ok) throw new Error("HTTP " + resp.status);
          hint.textContent = "验证成功，请回到雁书客户端继续操作。";
          hint.className = "hint ok";
          tip.textContent = "";
        }).catch(function (e) {
          hint.textContent = "提交验证结果失败：" + e.message + "，请刷新本页重试。";
          hint.className = "hint err";
        });
      },
      "error-callback": function (code) {
        tip.textContent = "人机验证失败（错误码 " + code + "）：请确认 Site Key 与当前访问域名匹配。";
      },
      "expired-callback": function () {
        tip.textContent = "验证已过期，请重新完成验证。";
      },
      "timeout-callback": function () {
        tip.textContent = "验证超时，请重新完成验证。";
      }
    });
  }
  boot();
})();
</script>
</body></html>`

// turnstileMessageHTML 只需要一行提示的错误页（会话过期 / 未开启）。
const turnstileMessageHTML = `<!doctype html>
<html lang="zh-CN"><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1">
<title>{{.Title}}</title>
<style>
body{font-family:system-ui,-apple-system,"PingFang SC","Microsoft YaHei",sans-serif;background:#f5f6f8;display:flex;align-items:center;justify-content:center;min-height:100vh;margin:0}
.card{background:#fff;border-radius:12px;padding:32px;max-width:420px;width:92%;box-shadow:0 2px 12px rgba(0,0,0,.08);box-sizing:border-box}
h1{font-size:18px;margin:0 0 12px}
.hint{color:#555;font-size:14px;line-height:1.7;margin:8px 0}
</style></head><body><div class="card">
<h1>{{.Title}}</h1>
<p class="hint">{{.Text}}</p>
</div></body></html>`
