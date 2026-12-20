//go:build smoke

// 群聊冒烟：建群（多成员）→ 群通话信令（多端 WS）→ 群管理（角色/改名/公告/退群/转让）。
// 需要真实起的 logic/gateway + MySQL/Redis（同 TestSmoke）。
package main

import (
	"bytes"
	"encoding/json"
	"fmt"
	"io"
	"net/http"
	"testing"
	"time"

	"im/internal/pb"
)

func regSmokeUser(t *testing.T, name string) (uid, token string) {
	t.Helper()
	code, reg := postJSON(t, logicURL+"/v1/register", "", map[string]any{
		"username": name, "password": "secret123", "nickname": name,
	})
	if code >= 300 {
		t.Fatalf("注册 %s 失败: %d %v", name, code, reg)
	}
	code, login := postJSON(t, logicURL+"/v1/login", "", map[string]any{
		"username": name, "password": "secret123",
	})
	if code >= 300 {
		t.Fatalf("登录 %s 失败: %d %v", name, code, login)
	}
	token, _ = login["token"].(string)
	_, me := getJSON(t, logicURL+"/v1/me", token)
	uid, _ = me["uid"].(string)
	if uid == "" || token == "" {
		t.Fatalf("注册/登录返回为空: %v", me)
	}
	return uid, token
}

func doSmokeJSON(t *testing.T, method, url, token string, body any) (int, []byte) {
	t.Helper()
	var rdr io.Reader
	if body != nil {
		b, _ := json.Marshal(body)
		rdr = bytes.NewReader(b)
	}
	req, _ := http.NewRequest(method, url, rdr)
	req.Header.Set("Content-Type", "application/json")
	if token != "" {
		req.Header.Set("Authorization", "Bearer "+token)
	}
	resp, err := (&http.Client{Timeout: 10 * time.Second}).Do(req)
	if err != nil {
		t.Fatalf("%s %s: %v", method, url, err)
	}
	defer resp.Body.Close()
	raw, _ := io.ReadAll(resp.Body)
	return resp.StatusCode, raw
}

type smokeMember struct {
	UID      string `json:"uid"`
	Nickname string `json:"nickname"`
	Role     string `json:"role"`
}

func smokeMembers(t *testing.T, token, convID string) []smokeMember {
	t.Helper()
	code, raw := doSmokeJSON(t, http.MethodGet, logicURL+"/v1/conversations/"+convID+"/members", token, nil)
	if code != 200 {
		t.Fatalf("列成员失败: %d %s", code, raw)
	}
	var out []smokeMember
	if err := json.Unmarshal(raw, &out); err != nil {
		t.Fatalf("解析成员失败: %v %s", err, raw)
	}
	return out
}

func smokeRole(members []smokeMember, uid string) string {
	for _, m := range members {
		if m.UID == uid {
			return m.Role
		}
	}
	return ""
}

func TestGroupSmoke(t *testing.T) {
	suffix := fmt.Sprintf("%d", time.Now().UnixNano()%1000000)
	auid, atok := regSmokeUser(t, "galice"+suffix)
	buid, btok := regSmokeUser(t, "gbob"+suffix)
	cuid, ctok := regSmokeUser(t, "gcarol"+suffix)

	// ---- 建群（多个成员）----
	code, raw := doSmokeJSON(t, http.MethodPost, logicURL+"/v1/conversations/group", atok, map[string]any{
		"name": "测试群" + suffix, "members": []string{buid, cuid},
	})
	if code != 200 {
		t.Fatalf("建群失败: %d %s", code, raw)
	}
	var created map[string]string
	_ = json.Unmarshal(raw, &created)
	convID := created["id"]
	if convID == "" {
		t.Fatalf("建群未返回 id: %s", raw)
	}
	if m := smokeMembers(t, atok, convID); len(m) != 3 || smokeRole(m, auid) != "owner" || smokeRole(m, buid) != "member" {
		t.Fatalf("初始成员/角色不对: %+v", m)
	}

	// ---- 群通话信令（真实 WS，多端）----
	aWS := dialAuthed(t, atok)
	bWS := dialAuthed(t, btok)
	cWS := dialAuthed(t, ctok)
	defer aWS.conn.Close()
	defer bWS.conn.Close()
	defer cWS.conn.Close()

	// 群主/管理员还没设，谁都能发起群通话：bob 发起
	bWS.send(&pb.Frame{Body: &pb.Frame_CallSignal{CallSignal: &pb.CallSignal{
		CallId: "gcall-local-" + suffix, Event: pb.CallEventType_CALL_INVITE, ConversationId: convID,
	}}})
	acc := bWS.waitFor(6*time.Second, "群通话发起人 ACCEPT", func(f *pb.Frame) bool {
		cs := f.GetCallSignal()
		return cs != nil && cs.Event == pb.CallEventType_CALL_ACCEPT && cs.ConversationId == convID
	}).GetCallSignal()
	if acc.CallId == "" || acc.RoomName == "" || acc.LivekitToken == "" {
		t.Fatalf("发起人 ACCEPT 缺字段: %+v", acc)
	}
	callID := acc.CallId

	// 其他成员（alice / carol）收到 Invite：带 conversationId、发起人 uid
	inv := aWS.waitFor(6*time.Second, "alice 收到群通话邀请", func(f *pb.Frame) bool {
		cs := f.GetCallSignal()
		return cs != nil && cs.Event == pb.CallEventType_CALL_INVITE && cs.ConversationId == convID
	}).GetCallSignal()
	if inv.CallId != callID || inv.Text != buid {
		t.Fatalf("邀请字段不对: %+v", inv)
	}
	cWS.waitFor(6*time.Second, "carol 收到群通话邀请", func(f *pb.Frame) bool {
		cs := f.GetCallSignal()
		return cs != nil && cs.Event == pb.CallEventType_CALL_INVITE && cs.ConversationId == convID
	})

	// alice 接听 → 拿到同一个房间的 token
	aWS.send(&pb.Frame{Body: &pb.Frame_CallSignal{CallSignal: &pb.CallSignal{
		CallId: callID, Event: pb.CallEventType_CALL_ACCEPT, ConversationId: convID,
	}}})
	accA := aWS.waitFor(6*time.Second, "alice 群通话 ACCEPT", func(f *pb.Frame) bool {
		cs := f.GetCallSignal()
		return cs != nil && cs.Event == pb.CallEventType_CALL_ACCEPT && cs.ConversationId == convID
	}).GetCallSignal()
	if accA.RoomName != acc.RoomName || accA.LivekitToken == "" {
		t.Fatalf("alice 入会信息不对: %+v", accA)
	}

	// alice 挂断 → bob 收到 HANGUP（带离开者 uid），群通话不结束
	aWS.send(&pb.Frame{Body: &pb.Frame_CallSignal{CallSignal: &pb.CallSignal{
		CallId: callID, Event: pb.CallEventType_CALL_HANGUP, ConversationId: convID,
	}}})
	h := bWS.waitFor(6*time.Second, "bob 收到 alice 离开", func(f *pb.Frame) bool {
		cs := f.GetCallSignal()
		return cs != nil && cs.Event == pb.CallEventType_CALL_HANGUP && cs.CallId == callID
	}).GetCallSignal()
	if h.Text != auid {
		t.Fatalf("HANGUP 应带离开者 uid，实际 %q", h.Text)
	}

	// bob 取消整场 → 还在响铃的 carol 收到 CANCEL
	bWS.send(&pb.Frame{Body: &pb.Frame_CallSignal{CallSignal: &pb.CallSignal{
		CallId: callID, Event: pb.CallEventType_CALL_CANCEL, ConversationId: convID,
	}}})
	cWS.waitFor(6*time.Second, "carol 收到群通话 CANCEL", func(f *pb.Frame) bool {
		cs := f.GetCallSignal()
		return cs != nil && cs.Event == pb.CallEventType_CALL_CANCEL && cs.CallId == callID
	})

	// ---- 群管理 ----
	// 普通成员不能改公告
	if c, _ := doSmokeJSON(t, http.MethodPut, logicURL+"/v1/groups/"+convID+"/announcement", ctok, map[string]any{"announcement": "x"}); c != 403 {
		t.Fatalf("普通成员改公告应 403，实际 %d", c)
	}
	// 群主设 bob 为管理员
	if c, raw := doSmokeJSON(t, http.MethodPut, logicURL+"/v1/groups/"+convID+"/roles", atok, map[string]any{"uid": buid, "role": "admin"}); c != 200 {
		t.Fatalf("设管理员失败: %d %s", c, raw)
	}
	if smokeRole(smokeMembers(t, atok, convID), buid) != "admin" {
		t.Fatal("bob 应为 admin")
	}
	// 管理员可改公告/改名
	if c, raw := doSmokeJSON(t, http.MethodPut, logicURL+"/v1/groups/"+convID+"/announcement", btok, map[string]any{"announcement": "周五开会"}); c != 200 {
		t.Fatalf("管理员改公告失败: %d %s", c, raw)
	}
	if c, raw := doSmokeJSON(t, http.MethodPut, logicURL+"/v1/groups/"+convID, btok, map[string]any{"name": "改名群"}); c != 200 {
		t.Fatalf("管理员改名失败: %d %s", c, raw)
	}
	_, info := getJSON(t, logicURL+"/v1/groups/"+convID+"/info", atok)
	if info["name"] != "改名群" || info["announcement"] != "周五开会" {
		t.Fatalf("群信息未更新: %v", info)
	}
	// 取消管理员
	if c, _ := doSmokeJSON(t, http.MethodPut, logicURL+"/v1/groups/"+convID+"/roles", atok, map[string]any{"uid": buid, "role": "member"}); c != 200 {
		t.Fatalf("取消管理员失败: %d", c)
	}
	// carol 退群；群主不能直接退群
	if c, _ := doSmokeJSON(t, http.MethodPost, logicURL+"/v1/groups/"+convID+"/leave", ctok, map[string]any{}); c != 200 {
		t.Fatalf("退群失败: %d", c)
	}
	if smokeRole(smokeMembers(t, atok, convID), cuid) != "" {
		t.Fatal("carol 退群后不应还在成员列表")
	}
	if c, _ := doSmokeJSON(t, http.MethodPost, logicURL+"/v1/groups/"+convID+"/leave", atok, map[string]any{}); c != 400 {
		t.Fatalf("群主退群应 400，实际 %d", c)
	}
	// 转让群主给 bob
	if c, raw := doSmokeJSON(t, http.MethodPut, logicURL+"/v1/groups/"+convID+"/owner", atok, map[string]any{"uid": buid}); c != 200 {
		t.Fatalf("转让群主失败: %d %s", c, raw)
	}
	m := smokeMembers(t, btok, convID)
	if smokeRole(m, buid) != "owner" || smokeRole(m, auid) != "member" {
		t.Fatalf("转让后角色不对: %+v", m)
	}
	_, info = getJSON(t, logicURL+"/v1/groups/"+convID+"/info", btok)
	if info["owner_uid"] != buid || info["my_role"] != "owner" {
		t.Fatalf("转让后 info 不对: %v", info)
	}
	t.Logf("✅ 群管理 + 群通话冒烟通过 conv=%s call=%s", convID, callID)
}
