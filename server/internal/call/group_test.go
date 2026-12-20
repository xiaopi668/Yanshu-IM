package call

import "testing"

func TestGroupCallLifecycle(t *testing.T) {
	m := NewManager("key", "secret")
	if s := m.GroupCallOfConversation("g_1"); s != nil {
		t.Fatal("新 manager 不应有进行中的群通话")
	}
	sess := m.StartGroupCall("u1", "g_1")
	if sess == nil || sess.CallID == "" || sess.RoomName == "" || sess.ConversationID != "g_1" {
		t.Fatalf("会话字段不对: %+v", sess)
	}
	if m.GroupCallOfConversation("g_1") != sess {
		t.Fatal("应按群会话找到进行中的群通话")
	}
	if m.GroupCall(sess.CallID) != sess {
		t.Fatal("应按 callID 找到群通话")
	}
	m.InviteGroupMembers(sess.CallID, []string{"u2", "u3"})
	if !sess.Invited["u2"] || !sess.Invited["u3"] {
		t.Fatal("被邀请成员应记入 Invited")
	}
	// u2 接听：拿到 token，进入参与者名单
	tok, joined, ok := m.JoinGroupCall(sess.CallID, "u2")
	if !ok || tok == "" || joined != sess {
		t.Fatal("u2 应能加入群通话并拿到 token")
	}
	if sess.Invited["u2"] {
		t.Fatal("加入后不应还在 Invited 里")
	}
	// u1 离开：u2 还在，会话不结束
	remaining, _, ended := m.LeaveGroupCall(sess.CallID, "u1")
	if ended || len(remaining) != 1 || remaining[0] != "u2" {
		t.Fatalf("u1 离开后 remaining=%v ended=%v", remaining, ended)
	}
	// u2 离开：最后一人走了 → 结束，并返回还在响铃的 u3
	remaining, invited, ended := m.LeaveGroupCall(sess.CallID, "u2")
	if !ended || len(remaining) != 0 {
		t.Fatalf("u2 离开后应结束: remaining=%v ended=%v", remaining, ended)
	}
	if len(invited) != 1 || invited[0] != "u3" {
		t.Fatalf("结束时应返回待响铃成员，实际 %v", invited)
	}
	if m.GroupCall(sess.CallID) != nil {
		t.Fatal("结束后会话应被删除")
	}
	// 结束后可以再开一场新通话
	s2 := m.StartGroupCall("u1", "g_1")
	if s2 == nil || s2.CallID == sess.CallID {
		t.Fatal("结束后的新通话应有新 callID")
	}
	parts, invs := m.EndGroupCall(s2.CallID)
	if len(parts) != 1 || parts[0] != "u1" || len(invs) != 0 {
		t.Fatalf("EndGroupCall parts=%v invs=%v", parts, invs)
	}
	if m.GroupCall(s2.CallID) != nil {
		t.Fatal("EndGroupCall 后应删除会话")
	}
	if _, _, ok := m.JoinGroupCall("nope", "u1"); ok {
		t.Fatal("不存在的 callID 不应 join 成功")
	}
}
