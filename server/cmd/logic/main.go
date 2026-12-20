// logic：HTTP 业务服务。注册/登录/好友/会话/历史/对象存储 + 二期（雁书号/通讯录/朋友圈）。
package main

import (
	"context"
	"crypto/rand"
	"database/sql"
	"encoding/hex"
	"encoding/json"
	"errors"
	"log"
	"net/http"
	"regexp"
	"strings"
	"time"

	"github.com/redis/go-redis/v9"
	"im/internal/auth"
	"im/internal/config"
	"im/internal/health"
	"im/internal/hub"
	"im/internal/messaging"
	"im/internal/metrics"
	"im/internal/migrate"
	"im/internal/siteconf"
	"im/internal/storage"
	"im/internal/store"
	"im/internal/userstate"
)

type apiv1 struct {
	cfg *config.Config
	db  *store.DB
	msg *messaging.Service
	// objects 对象存储句柄：可能晚于进程就绪，读方一律走 objects.Get()
	objects *storage.Ref
	hub     *hub.Hub
	rdb     *redis.Client
}

var yidRe = regexp.MustCompile(`^[a-zA-Z][a-zA-Z0-9_-]{4,19}$`)

// version 构建版本，由 -ldflags "-X main.version=..." 注入（见 deploy/Dockerfile）
var version = "dev"

// defaultLogicNodeID 单实例部署时的雪花节点号（多副本必须用 IM_NODE_ID 区分）
const defaultLogicNodeID = 2

func main() {
	cfg := config.Load()
	log.Printf("[logic] version=%s", version)
	if err := cfg.CheckSecrets(); err != nil {
		log.Fatalf("[logic] %v", err)
	}
	sqldb, err := store.NewMySQL(cfg.MySQLDSN)
	if err != nil {
		log.Fatalf("mysql: %v", err)
	}
	migrate.Run(sqldb)
	rdb := store.NewRedis(cfg.RedisAddr, cfg.RedisPass)
	db := store.Wrap(sqldb)
	h := hub.New()
	// 接入 Redis 总线：logic 自身不持有 WS 连接，只发布（好友/群事件推给 gateway）
	h.AttachBus(context.Background(), rdb, false)
	nodeID := cfg.NodeID
	if nodeID == 0 {
		nodeID = defaultLogicNodeID
		log.Printf("[logic] IM_NODE_ID 未设置，使用默认节点号 %d；多副本部署时必须给每个实例显式设置不同值", nodeID)
	}
	msgSvc := messaging.New(sqldb, rdb, h, nodeID)

	objects := &storage.Ref{}
	a := &apiv1{cfg: cfg, db: db, msg: msgSvc, objects: objects, hub: h, rdb: rdb}
	// 对象存储后台就绪：绝不阻塞 HTTP 监听。
	// 曾经为了等 MinIO 在监听前重试，结果存储一挂整个 API 就长时间不可用 ——
	// 附件不可用不该拖垮登录、消息、好友这些与存储无关的功能。
	go storage.ConnectWithRetry(cfg, objects, nil)
	checkStorageReachability(cfg)
	a.startArchiver()

	mux := http.NewServeMux()
	// 一期
	mux.HandleFunc("POST /v1/register", a.register)
	mux.HandleFunc("POST /v1/login", a.login)
	mux.Handle("GET /v1/me", a.authed(a.me))
	mux.Handle("GET /v1/friends", a.authed(a.listFriends))
	mux.Handle("POST /v1/friends", a.authed(a.addFriend))
	mux.Handle("GET /v1/conversations", a.authed(a.listConversations))
	mux.Handle("POST /v1/conversations/single", a.authed(a.createSingle))
	mux.Handle("POST /v1/conversations/group", a.authed(a.createGroup))
	mux.Handle("GET /v1/conversations/{id}/members", a.authed(a.listMembers))
	mux.Handle("GET /v1/conversations/{id}/history", a.authed(a.history))
	mux.Handle("POST /v1/upload-token", a.authed(a.uploadToken))
	// 下载只认「短时票据」：票据是 HMAC 签名、与单个对象 key 绑定、10 分钟过期。
	// 之所以不挂 authed，是因为按钮会在系统浏览器里 openUrl，带不上 Authorization 头；
	// 票据本身就是这次下载的授权凭证，登录 JWT 不再出现在任何 URL 里。
	mux.HandleFunc("GET /v1/download", a.download)
	mux.Handle("POST /v1/attachments/ticket", a.authed(a.attachmentTicket))
	// 二期：雁书号
	mux.Handle("GET /v1/users/search", a.authed(a.searchUser))
	// 四期：站点配置 / 邮箱验证码 / OIDC
	mux.HandleFunc("GET /v1/site-config", a.publicSiteConfig)
	// 原生端（Android / 桌面）的人机验证：托管验证页 + 会话轮询（见 turnstile.go）
	mux.HandleFunc("POST /v1/turnstile/session", a.turnstileSession)
	// 内建人机验证（工作量证明）：不依赖 Cloudflare 与 WebView
	mux.HandleFunc("GET /v1/human/challenge", a.humanChallenge)
	mux.HandleFunc("GET /v1/turnstile/verify", a.turnstileVerifyPage)
	mux.HandleFunc("POST /v1/turnstile/verify", a.turnstileVerifySubmit)
	mux.HandleFunc("GET /v1/turnstile/session/{id}", a.turnstileSessionStatus)
	mux.HandleFunc("POST /v1/email/send-code", a.sendEmailCode)
	mux.HandleFunc("GET /v1/oidc/{name}/authorize", a.oidcAuthorize)
	mux.HandleFunc("GET /v1/oidc/{name}/callback", a.oidcCallback)
	// OIDC 授权成功后的落地页（token 走 fragment，见 oidcDonePage）
	mux.HandleFunc("GET /oidc-done", a.oidcDonePage)
	mux.Handle("PUT /v1/me/yid", a.authed(a.changeYid))
	mux.Handle("PUT /v1/me", a.authed(a.updateMe))
	// 账号自助：改密码 / 改邮箱 / 退出其它设备
	mux.Handle("POST /v1/me/password", a.authed(a.changePassword))
	mux.Handle("POST /v1/me/logout-others", a.authed(a.logoutOtherDevices))
	mux.Handle("PUT /v1/me/email", a.authed(a.setEmail))
	// 两步验证（TOTP）
	mux.Handle("GET /v1/me/totp", a.authed(a.totpStatus))
	mux.Handle("POST /v1/me/totp/setup", a.authed(a.totpSetup))
	mux.Handle("POST /v1/me/totp/enable", a.authed(a.totpEnable))
	mux.Handle("POST /v1/me/totp/disable", a.authed(a.totpDisable))
	// 通行密钥（WebAuthn）：绑定需要登录态；登录是公开接口
	mux.Handle("POST /v1/me/passkey/begin", a.authed(a.passkeyBegin))
	mux.Handle("POST /v1/me/passkey/finish", a.authed(a.passkeyFinish))
	mux.Handle("GET /v1/me/passkey", a.authed(a.passkeyList))
	mux.Handle("DELETE /v1/me/passkey/{id}", a.authed(a.passkeyDelete))
	mux.HandleFunc("POST /v1/passkey/login/begin", a.passkeyLoginBegin)
	mux.HandleFunc("POST /v1/passkey/login/finish", a.passkeyLoginFinish)
	// 忘记密码：邮箱验证码重置（未登录可用）
	mux.HandleFunc("POST /v1/password/reset", a.resetPassword)
	// 二期：通讯录
	mux.Handle("POST /v1/contacts/request", a.authed(a.contactRequest))
	mux.Handle("POST /v1/contacts/{id}/accept", a.authed(a.contactAccept))
	mux.Handle("POST /v1/contacts/{id}/reject", a.authed(a.contactReject))
	mux.Handle("GET /v1/contacts", a.authed(a.listContacts))
	mux.Handle("GET /v1/contacts/requests", a.authed(a.listContactRequests))
	mux.Handle("PUT /v1/contacts/{uid}/remark", a.authed(a.setRemark))
	mux.Handle("DELETE /v1/contacts/{uid}", a.authed(a.removeContact))
	// 二期：朋友圈
	mux.Handle("POST /v1/moments", a.authed(a.createMoment))
	mux.Handle("GET /v1/moments/feed", a.authed(a.momentFeed))
	mux.Handle("GET /v1/moments/mine", a.authed(a.momentMine))
	mux.Handle("POST /v1/moments/{id}/like", a.authed(a.momentLike))
	mux.Handle("DELETE /v1/moments/{id}/like", a.authed(a.momentUnlike))
	mux.Handle("POST /v1/moments/{id}/comment", a.authed(a.momentComment))
	mux.Handle("DELETE /v1/moments/{id}", a.authed(a.deleteMoment))
	// 三期：搜索 / 群管理 / 头像
	mux.Handle("GET /v1/search", a.authed(a.searchMessages))
	mux.Handle("GET /v1/groups/{id}/info", a.authed(a.getGroupInfo))
	mux.Handle("PUT /v1/groups/{id}/announcement", a.authed(a.setAnnouncement))
	mux.Handle("DELETE /v1/groups/{id}/members/{uid}", a.authed(a.kickMember))
	mux.Handle("PUT /v1/groups/{id}/roles", a.authed(a.setGroupRole))
	mux.Handle("PUT /v1/groups/{id}", a.authed(a.renameGroup))
	mux.Handle("POST /v1/groups/{id}/leave", a.authed(a.leaveGroup))
	mux.Handle("PUT /v1/groups/{id}/owner", a.authed(a.transferOwner))
	mux.Handle("POST /v1/conversations/{id}/members", a.authed(a.addMembersEnhanced))
	mux.Handle("PUT /v1/me/avatar", a.authed(a.setAvatar))

	// 探针与指标：编排系统据此判断能否摘流量，运维据此看请求分布
	mux.HandleFunc("GET /healthz", health.Handler("logic", version, sqldb, rdb))
	mux.HandleFunc("GET /metrics", metrics.Handler())

	log.Printf("[logic] listening on %s", cfg.LogicAddr)
	log.Fatal(http.ListenAndServe(cfg.LogicAddr, metrics.Instrument("logic", cors(cfg, mux))))
}

// cors 允许 Web 端跨源调用（私有化部署场景，浏览器客户端与 API 常不同源）。
// 配置了 IM_ALLOWED_ORIGINS 时严格匹配并回显该来源，否则保持原有的 * 行为。
func cors(cfg *config.Config, next http.Handler) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		origin := r.Header.Get("Origin")
		if len(cfg.AllowedOrigins) > 0 {
			if !cfg.OriginAllowed(origin) {
				w.WriteHeader(http.StatusForbidden)
				return
			}
			if origin != "" {
				w.Header().Set("Access-Control-Allow-Origin", origin)
			}
		} else {
			w.Header().Set("Access-Control-Allow-Origin", "*")
		}
		w.Header().Add("Vary", "Origin")
		w.Header().Set("Access-Control-Allow-Methods", "GET, POST, PUT, DELETE, OPTIONS")
		w.Header().Set("Access-Control-Allow-Headers", "Content-Type, Authorization")
		if r.Method == http.MethodOptions {
			w.WriteHeader(http.StatusNoContent)
			return
		}
		next.ServeHTTP(w, r)
	})
}

// ---------- auth middleware ----------

type authedHandler func(w http.ResponseWriter, r *http.Request, uid string)

func (a *apiv1) authed(next authedHandler) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		// 只认 Authorization 头：query token 会进入访问日志、Referer、浏览器历史，
		// 而登录 token 有 7 天有效期，一旦进 URL 就等于长期泄露。附件下载改用短时票据。
		tok := strings.TrimPrefix(r.Header.Get("Authorization"), "Bearer ")
		claims, err := auth.ParseToken(a.cfg.JWTSecret, tok)
		if err != nil {
			writeJSON(w, 401, map[string]string{"error": "unauthorized"})
			return
		}
		// 封禁与令牌撤销：每个请求都校验。
		// 缺了这一步，封禁对 REST 就是摆设（旧 JWT 照样能用 7 天），
		// 管理员重置密码也切不断攻击者手上的会话。
		st, err := userstate.Get(r.Context(), a.db.DB, a.rdb, claims.UID)
		if err != nil {
			// 查不到状态就拒绝：宁可短暂不可用，也不能让已封禁/已撤销的令牌继续通行
			writeJSON(w, 503, map[string]string{"error": "account state unavailable"})
			return
		}
		if st.Disabled {
			writeJSON(w, 403, map[string]string{"error": "account disabled"})
			return
		}
		if claims.Ver < st.TokenVersion {
			writeJSON(w, 401, map[string]string{"error": "token revoked"})
			return
		}
		next(w, r, claims.UID)
	})
}

func writeJSON(w http.ResponseWriter, status int, v any) {
	w.Header().Set("Content-Type", "application/json")
	w.WriteHeader(status)
	_ = json.NewEncoder(w).Encode(v)
}

func fail(w http.ResponseWriter, status int, err error) {
	msg := err.Error()
	// 不要把 Go 的 JSON 解析错误原样丢给用户。
	// 例如客户端手拼 JSON 遇到换行时会得到：
	//   invalid character '\n' in string literal
	// 用户看不懂，也定位不到问题（这是真实发生过的）。
	if isJSONSyntaxError(msg) {
		msg = "请求格式不正确"
	}
	writeJSON(w, status, map[string]string{"error": msg})
}

// isJSONSyntaxError 判断是不是 encoding/json 的语法类错误
func isJSONSyntaxError(msg string) bool {
	switch {
	case strings.Contains(msg, "invalid character"),
		strings.Contains(msg, "unexpected end of JSON input"),
		strings.Contains(msg, "cannot unmarshal"),
		strings.Contains(msg, "json: "):
		return true
	}
	return false
}

// ---------- 注册 / 登录 ----------

func genYid() string {
	b := make([]byte, 5)
	_, _ = rand.Read(b)
	return "ys" + hex.EncodeToString(b)
}

// genUniqueYid 生成一个未被占用的雁书号（撞号重试）。
// 注册与 OIDC 自动建号都走这里 —— 保证生成的号一定满足 yidRe。
func (a *apiv1) genUniqueYid() string {
	yid := genYid()
	for i := 0; i < 5; i++ {
		var n int
		if err := a.db.QueryRow(`SELECT COUNT(*) FROM user WHERE yid=?`, yid).Scan(&n); err != nil {
			break
		}
		if n == 0 {
			break
		}
		yid = genYid()
	}
	return yid
}

func genID() string {
	b := make([]byte, 8)
	_, _ = rand.Read(b)
	return hex.EncodeToString(b)
}

func (a *apiv1) register(w http.ResponseWriter, r *http.Request) {
	if err := a.rateLimit(r, "register", a.cfg.AuthRateLimit, 5*time.Minute); err != nil {
		fail(w, 429, err)
		return
	}
	var req struct {
		Username       string `json:"username"`
		Password       string `json:"password"`
		Nickname       string `json:"nickname"`
		Yid            string `json:"yid"`
		Email          string `json:"email"`
		EmailCode      string `json:"email_code"`
		TurnstileToken string `json:"turnstile_token"`
	}
	if err := json.NewDecoder(r.Body).Decode(&req); err != nil {
		fail(w, 400, err)
		return
	}
	if len(req.Username) < 3 || len(req.Password) < 6 {
		fail(w, 400, errors.New("username>=3, password>=6"))
		return
	}
	// 认证增强：注册开关 / Turnstile / 邮箱验证码
	acfg := a.siteConf()
	if !acfg.RegistrationEnabled {
		fail(w, 403, errors.New("站点已关闭注册"))
		return
	}
	if humanMode(acfg) != "none" {
		if err := a.checkHuman(acfg, req.TurnstileToken, clientIP(r, a.cfg.TrustProxy)); err != nil {
			fail(w, 403, err)
			return
		}
	}
	email := strings.ToLower(strings.TrimSpace(req.Email))
	if acfg.EmailCodeEnabled {
		if email == "" {
			fail(w, 400, errors.New("请填写邮箱并完成验证码校验"))
			return
		}
		if err := siteconf.CheckEmailCode(a.rdb, email, req.EmailCode); err != nil {
			fail(w, 400, err)
			return
		}
	}
	yid := req.Yid
	if yid == "" {
		yid = a.genUniqueYid()
	} else {
		if !yidRe.MatchString(yid) {
			fail(w, 400, errors.New("yid: 5-20位，字母开头，可含数字/_/-"))
			return
		}
	}
	hash, err := auth.HashPassword(req.Password)
	if err != nil {
		fail(w, 500, err)
		return
	}
	uid := a.msg.ID.Next()
	nick := req.Nickname
	if nick == "" {
		nick = req.Username
	}
	_, err = a.db.Exec(
		`INSERT INTO user(uid, username, password_hash, nickname, yid, yid_changed, email, created_at) VALUES(?,?,?,?,?,?,?,?)`,
		uid, req.Username, hash, nick, yid, 0, nullIfEmpty(email), time.Now().UnixMilli())
	if err != nil {
		if strings.Contains(err.Error(), "uk_yid") {
			fail(w, 409, errors.New("雁书号已被占用"))
			return
		}
		fail(w, 409, errors.New("username taken"))
		return
	}
	// 新账号版本 0（注册后立刻可用）
	tok, _ := auth.MakeToken(a.cfg.JWTSecret, uid, "", 0)
	writeJSON(w, 200, map[string]any{"uid": uid, "yid": yid, "token": tok})
}

var (
	errBadCredential  = errors.New("bad credentials")
	errAmbiguousEmail = errors.New("该邮箱绑定了多个账号，请改用用户名或雁书号登录")
)

// lookupLoginUser 把登录标识解析成唯一账号。
//
// 依次尝试：用户名 / 雁书号（都是唯一的），再尝试邮箱。
// 邮箱在库里**没有唯一索引**（历史原因），同一邮箱可能挂在多个账号上，
// 那种情况必须明确报错而不是随便挑一个 —— 否则会出现「用我的邮箱登进了别人的账号」。
func (a *apiv1) lookupLoginUser(ident string) (uid, hash string, err error) {
	ident = strings.TrimSpace(ident)
	if ident == "" {
		return "", "", errBadCredential
	}
	err = a.db.QueryRow(
		`SELECT uid, password_hash FROM user WHERE username=? OR yid=?`, ident, ident,
	).Scan(&uid, &hash)
	if err == nil {
		return uid, hash, nil
	}
	if !errors.Is(err, sql.ErrNoRows) {
		return "", "", err
	}
	// 退回按邮箱匹配；故意不带 password_hash，先判断是否唯一
	rows, qerr := a.db.Query(`SELECT uid FROM user WHERE email=? AND email<>'' LIMIT 2`, ident)
	if qerr != nil {
		return "", "", qerr
	}
	defer rows.Close()
	var uids []string
	for rows.Next() {
		var u string
		if scanErr := rows.Scan(&u); scanErr != nil {
			return "", "", scanErr
		}
		uids = append(uids, u)
	}
	if err := rows.Err(); err != nil {
		return "", "", err
	}
	switch len(uids) {
	case 0:
		return "", "", sql.ErrNoRows
	case 1:
		if err := a.db.QueryRow(`SELECT password_hash FROM user WHERE uid=?`, uids[0]).Scan(&hash); err != nil {
			return "", "", err
		}
		return uids[0], hash, nil
	default:
		return "", "", errAmbiguousEmail
	}
}

func (a *apiv1) login(w http.ResponseWriter, r *http.Request) {
	if err := a.rateLimit(r, "login", a.cfg.AuthRateLimit, 5*time.Minute); err != nil {
		fail(w, 429, err)
		return
	}
	var req struct {
		Username       string `json:"username"`
		Password       string `json:"password"`
		Platform       string `json:"platform"`
		TurnstileToken string `json:"turnstile_token"`
		TotpCode       string `json:"totp_code"`
	}
	if err := json.NewDecoder(r.Body).Decode(&req); err != nil {
		fail(w, 400, err)
		return
	}
	// 人机验证必须前置到凭据比对之前：放在后面等于「猜对了密码才需要过验证」，
	// 对撞库/爆破零防护（注册侧本来就是前置的）。
	acfg := a.siteConf()
	if humanMode(acfg) != "none" {
		if err := a.checkHuman(acfg, req.TurnstileToken, clientIP(r, a.cfg.TrustProxy)); err != nil {
			fail(w, 403, err)
			return
		}
	}
	uid, hash, err := a.lookupLoginUser(req.Username)
	if err != nil {
		// 账号不存在与口令错误返回同一句，避免变成账号枚举接口
		if errors.Is(err, errAmbiguousEmail) {
			fail(w, 409, err)
		} else if errors.Is(err, sql.ErrNoRows) || errors.Is(err, errBadCredential) {
			fail(w, 401, errors.New("bad credentials"))
		} else {
			fail(w, 500, err)
		}
		return
	}
	if !auth.CheckPassword(hash, req.Password) {
		fail(w, 401, errors.New("bad credentials"))
		return
	}
	// 第二因子：密码对了还不够。
	// 注意顺序 —— 放在封禁检查之前，避免一个已开启 2FA 的封禁账号先暴露「封禁」状态。
	// 两种失败都回 401（不区分「没填」与「填错」给外部），但带 totp_required 让客户端
	// 把验证码输入框亮出来，而不是提示「密码错误」让用户去改密。
	if ok, required, terr := a.verifyLoginTotp(r.Context(), uid, req.TotpCode); terr != nil {
		fail(w, 500, terr)
		return
	} else if !ok {
		msg := "需要两步验证验证码"
		if strings.TrimSpace(req.TotpCode) != "" {
			msg = "两步验证码不正确"
		}
		writeJSON(w, 401, map[string]any{"error": msg, "totp_required": required})
		return
	}
	// 封禁检查 + 取当前令牌版本（新签发的 token 必须带上它，否则立即被中间件判为已撤销）
	st, err := userstate.Get(r.Context(), a.db.DB, a.rdb, uid)
	if err != nil {
		fail(w, 500, err)
		return
	}
	if st.Disabled {
		fail(w, 403, errors.New("account disabled"))
		return
	}
	tok, _ := auth.MakeToken(a.cfg.JWTSecret, uid, req.Platform, st.TokenVersion)
	writeJSON(w, 200, map[string]string{"uid": uid, "token": tok})
}

func (a *apiv1) me(w http.ResponseWriter, r *http.Request, uid string) {
	var u struct {
		UID      string
		Username string
		Nickname string
		Avatar   string
		Yid      string
	}
	var changed int
	err := a.db.QueryRow(`SELECT uid, username, nickname, avatar_url, COALESCE(yid,''), yid_changed FROM user WHERE uid=?`, uid).
		Scan(&u.UID, &u.Username, &u.Nickname, &u.Avatar, &u.Yid, &changed)
	if err != nil {
		fail(w, 404, err)
		return
	}
	writeJSON(w, 200, map[string]any{
		"uid": u.UID, "username": u.Username, "nickname": u.Nickname, "avatar": u.Avatar,
		"yid": u.Yid, "yid_changed": changed == 1,
	})
}

// changeYid 改雁书号（仅一次）
func (a *apiv1) changeYid(w http.ResponseWriter, r *http.Request, uid string) {
	var req struct {
		Yid string `json:"yid"`
	}
	if err := json.NewDecoder(r.Body).Decode(&req); err != nil {
		fail(w, 400, err)
		return
	}
	if !yidRe.MatchString(req.Yid) {
		fail(w, 400, errors.New("yid: 5-20位，字母开头，可含数字/_/-"))
		return
	}
	var changed int
	var cur string
	if err := a.db.QueryRow(`SELECT yid_changed, COALESCE(yid,'') FROM user WHERE uid=?`, uid).Scan(&changed, &cur); err != nil {
		fail(w, 404, err)
		return
	}
	if changed == 1 {
		fail(w, 403, errors.New("雁书号只能修改一次"))
		return
	}
	if _, err := a.db.Exec(`UPDATE user SET yid=?, yid_changed=1 WHERE uid=?`, req.Yid, uid); err != nil {
		if strings.Contains(err.Error(), "uk_yid") {
			fail(w, 409, errors.New("雁书号已被占用"))
			return
		}
		fail(w, 500, err)
		return
	}
	writeJSON(w, 200, map[string]string{"yid": req.Yid})
}

// searchUser 按雁书号精确查找（添加好友用）
func (a *apiv1) searchUser(w http.ResponseWriter, r *http.Request, uid string) {
	yid := r.URL.Query().Get("yid")
	if yid == "" {
		fail(w, 400, errors.New("missing yid"))
		return
	}
	var fu, nick string
	err := a.db.QueryRow(`SELECT uid, nickname FROM user WHERE yid=?`, yid).Scan(&fu, &nick)
	if errors.Is(err, sql.ErrNoRows) {
		fail(w, 404, errors.New("用户不存在"))
		return
	}
	if err != nil {
		fail(w, 500, err)
		return
	}
	writeJSON(w, 200, map[string]string{"uid": fu, "yid": yid, "nickname": nick})
}

// updateMe 修改个人资料（昵称等）
func (a *apiv1) updateMe(w http.ResponseWriter, r *http.Request, uid string) {
	// 用指针区分「没传」和「传了空串」，这样只改昵称、只改用户名、两个一起改都成立
	var req struct {
		Nickname *string `json:"nickname"`
		Username *string `json:"username"`
	}
	if err := json.NewDecoder(r.Body).Decode(&req); err != nil {
		fail(w, 400, err)
		return
	}
	if req.Nickname == nil && req.Username == nil {
		fail(w, 400, errors.New("nickname 或 username 至少要传一个"))
		return
	}
	if req.Nickname != nil {
		nick := strings.TrimSpace(*req.Nickname)
		if nick == "" {
			fail(w, 400, errors.New("nickname 不能为空"))
			return
		}
		if _, err := a.db.Exec(`UPDATE user SET nickname=? WHERE uid=?`, nick, uid); err != nil {
			fail(w, 500, err)
			return
		}
	}
	// 用户名（登录名）可改；OIDC 自动建的 oidc_xxx_xxx 会留下一个难看的用户名，这里给改掉的口子
	if req.Username != nil {
		name := strings.TrimSpace(*req.Username)
		if len([]rune(name)) < 3 {
			fail(w, 400, errors.New("用户名至少 3 个字符"))
			return
		}
		if strings.ContainsAny(name, " \t\r\n") {
			fail(w, 400, errors.New("用户名不能包含空格"))
			return
		}
		if _, err := a.db.Exec(`UPDATE user SET username=? WHERE uid=?`, name, uid); err != nil {
			if strings.Contains(err.Error(), "uk_username") {
				fail(w, 409, errors.New("用户名已被占用"))
				return
			}
			fail(w, 500, err)
			return
		}
	}
	writeJSON(w, 200, map[string]bool{"ok": true})
}

// checkStorageReachability 启动自检：对象存储地址是不是「浏览器够得着」的地址。
//
// 附件是客户端直传（预签名 URL 由浏览器直接 PUT），所以 IM_STORAGE_ENDPOINT 必须是
// 外部可达的主机名/IP。填成容器内名称（minio:9000）或 127.0.0.1 时：
//   - 服务端自己上传/下载没问题（同网络）
//   - 浏览器直传必然失败，表现为「附件发不出去」，且错误信息与网络错误无异
//
// 这是一个很难自查的部署坑，因此在启动日志里直接点出来。
func checkStorageReachability(cfg *config.Config) {
	ep := cfg.StorageEndpoint
	if ep == "" {
		return
	}
	host := ep
	if i := strings.LastIndex(host, ":"); i > 0 {
		host = host[:i]
	}
	private := host == "127.0.0.1" || host == "localhost" || host == "::1" ||
		!strings.Contains(host, ".")
	if private && cfg.PublicBaseURL != "" {
		log.Printf("[storage] 警告: IM_STORAGE_ENDPOINT=%s 看起来是内网地址，而站点对外地址是 %s。"+
			"附件由浏览器直传，预签名地址必须外部可达，否则用户会看到「附件发送失败」。",
			ep, cfg.PublicBaseURL)
	}
}
