// Package call 音视频通话信令（1v1 + 群聊多人群通话）。
// 媒体面由自托管 LiveKit SFU 承载；本包只处理 invite/accept/reject/hangup 状态机并签发 room token。
package call

import (
	"crypto/rand"
	"encoding/hex"
	"fmt"
	"sync"
	"time"

	lkauth "github.com/livekit/protocol/auth"
)

var ErrBusy = fmt.Errorf("peer busy")

const ringTimeout = 60 * time.Second

// Manager 通话状态机（单机版；多实例时可挪 Redis）
type Manager struct {
	mu sync.Mutex
	// callID -> 进行中的通话
	calls map[string]*Session
	// 被叫UID -> 待接听 invite
	pending map[string]*Invite
	// 群聊通话：callID -> 群通话会话（一个群同一时间只有一场：后来的直接加入）
	groupCalls map[string]*GroupSession
	// 签发 LiveKit token 的密钥
	apiKey    string
	apiSecret string
}

type Invite struct {
	CallID   string
	RoomName string
	FromUID  string
	ToUID    string
	Created  time.Time
}

type Session struct {
	CallID   string
	RoomName string
	A, B     string
	Created  time.Time
}

func NewManager(apiKey, apiSecret string) *Manager {
	return &Manager{
		calls:      map[string]*Session{},
		pending:    map[string]*Invite{},
		groupCalls: map[string]*GroupSession{},
		apiKey:     apiKey,
		apiSecret:  apiSecret,
	}
}

// GroupSession 群聊通话会话：一个群同一时间只保留一场，成员可以随时加入/离开。
type GroupSession struct {
	CallID         string
	RoomName       string
	ConversationID string
	Caller         string
	// 已在通话里的成员
	Participants map[string]bool
	// 已邀请但还没接听/加入的成员
	Invited map[string]bool
	Created time.Time
}

// GroupCallOfConversation 找这个群当前进行中的群通话（没有则 nil）
func (m *Manager) GroupCallOfConversation(convID string) *GroupSession {
	m.mu.Lock()
	defer m.mu.Unlock()
	for _, s := range m.groupCalls {
		if s.ConversationID == convID {
			return s
		}
	}
	return nil
}

// GroupCall 按 callID 找群通话会话
func (m *Manager) GroupCall(callID string) *GroupSession {
	m.mu.Lock()
	defer m.mu.Unlock()
	return m.groupCalls[callID]
}

// StartGroupCall 发起群通话：创建会话，发起人视为已加入
func (m *Manager) StartGroupCall(caller, convID string) *GroupSession {
	m.mu.Lock()
	defer m.mu.Unlock()
	callID := genID()
	s := &GroupSession{
		CallID:         callID,
		RoomName:       "call-" + callID,
		ConversationID: convID,
		Caller:         caller,
		Participants:   map[string]bool{caller: true},
		Invited:        map[string]bool{},
		Created:        time.Now(),
	}
	m.groupCalls[callID] = s
	return s
}

// InviteGroupMembers 把成员记为「已邀请」（客户端没接听前属于 Invited）
func (m *Manager) InviteGroupMembers(callID string, uids []string) {
	m.mu.Lock()
	defer m.mu.Unlock()
	if s := m.groupCalls[callID]; s != nil {
		for _, uid := range uids {
			if !s.Participants[uid] {
				s.Invited[uid] = true
			}
		}
	}
}

// JoinGroupCall 成员加入群通话：返回 LiveKit token
func (m *Manager) JoinGroupCall(callID, uid string) (string, *GroupSession, bool) {
	m.mu.Lock()
	defer m.mu.Unlock()
	s := m.groupCalls[callID]
	if s == nil {
		return "", nil, false
	}
	s.Participants[uid] = true
	delete(s.Invited, uid)
	return m.issue(uid, s.RoomName), s, true
}

// LeaveGroupCall 成员离开：返回还在通话里的成员、还在响铃的成员、会话是否已结束
func (m *Manager) LeaveGroupCall(callID, uid string) (remaining, invited []string, ended bool) {
	m.mu.Lock()
	defer m.mu.Unlock()
	s := m.groupCalls[callID]
	if s == nil {
		return nil, nil, true
	}
	delete(s.Participants, uid)
	delete(s.Invited, uid)
	for u := range s.Participants {
		remaining = append(remaining, u)
	}
	if len(s.Participants) == 0 {
		for u := range s.Invited {
			invited = append(invited, u)
		}
		delete(m.groupCalls, callID)
		return nil, invited, true
	}
	for u := range s.Invited {
		invited = append(invited, u)
	}
	return remaining, invited, false
}

// EndGroupCall 结束整场群通话（发起人取消），返回参与者与待接听成员名单
func (m *Manager) EndGroupCall(callID string) (participants, invited []string) {
	m.mu.Lock()
	defer m.mu.Unlock()
	s := m.groupCalls[callID]
	if s == nil {
		return nil, nil
	}
	for u := range s.Participants {
		participants = append(participants, u)
	}
	for u := range s.Invited {
		invited = append(invited, u)
	}
	delete(m.groupCalls, callID)
	return participants, invited
}

// PollStaleGroupCalls 清理长时间没结束的群通话（都掉线了的僵尸会话）
func (m *Manager) PollStaleGroupCalls(maxAge time.Duration) []*GroupSession {
	m.mu.Lock()
	defer m.mu.Unlock()
	var stale []*GroupSession
	for id, s := range m.groupCalls {
		if time.Since(s.Created) > maxAge {
			stale = append(stale, s)
			delete(m.groupCalls, id)
		}
	}
	return stale
}

func genID() string {
	b := make([]byte, 8)
	_, _ = rand.Read(b)
	return hex.EncodeToString(b)
}

// StartInvite 发起：登记 pending。若被叫已有待接听邀请，返回 busy。
func (m *Manager) StartInvite(fromUID, toUID string) (*Invite, error) {
	m.mu.Lock()
	defer m.mu.Unlock()
	if _, busy := m.pending[toUID]; busy {
		return nil, ErrBusy
	}
	callID := genID()
	inv := &Invite{
		CallID:   callID,
		RoomName: "call-" + callID,
		FromUID:  fromUID,
		ToUID:    toUID,
		Created:  time.Now(),
	}
	m.pending[toUID] = inv
	return inv, nil
}

// Accept 被叫接听：建立通话会话，返回双方各自的 LiveKit token
func (m *Manager) Accept(callID, byUID string) (tokenA, tokenB string, ok bool) {
	m.mu.Lock()
	defer m.mu.Unlock()
	inv, has := m.pending[byUID]
	if !has || inv.CallID != callID {
		return "", "", false
	}
	delete(m.pending, byUID)
	s := &Session{CallID: callID, RoomName: inv.RoomName, A: inv.FromUID, B: byUID, Created: time.Now()}
	m.calls[callID] = s
	tokenA = m.issue(inv.FromUID, inv.RoomName)
	tokenB = m.issue(byUID, inv.RoomName)
	return tokenA, tokenB, true
}

func (m *Manager) Cancel(callID string) {
	m.mu.Lock()
	defer m.mu.Unlock()
	for uid, inv := range m.pending {
		if inv.CallID == callID {
			delete(m.pending, uid)
		}
	}
}

func (m *Manager) InviteOf(toUID string) *Invite {
	m.mu.Lock()
	defer m.mu.Unlock()
	return m.pending[toUID]
}

func (m *Manager) Session(callID string) *Session {
	m.mu.Lock()
	defer m.mu.Unlock()
	return m.calls[callID]
}

// PollExpired 清理超时未接听的邀请，返回被取消的邀请（供 gateway 推 CALL_TIMEOUT）
func (m *Manager) PollExpired() []*Invite {
	m.mu.Lock()
	defer m.mu.Unlock()
	var cancelled []*Invite
	for uid, inv := range m.pending {
		if time.Since(inv.Created) > ringTimeout {
			delete(m.pending, uid)
			cancelled = append(cancelled, inv)
		}
	}
	return cancelled
}

// PollStaleSessions 清理长时间未挂断的僵尸会话（如双方都掉线），返回被清理的会话
func (m *Manager) PollStaleSessions(maxAge time.Duration) []*Session {
	m.mu.Lock()
	defer m.mu.Unlock()
	var stale []*Session
	for id, s := range m.calls {
		if time.Since(s.Created) > maxAge {
			delete(m.calls, id)
			stale = append(stale, s)
		}
	}
	return stale
}

// End 挂断：释放会话，避免 calls 表常驻内存
func (m *Manager) End(callID string) {
	m.mu.Lock()
	defer m.mu.Unlock()
	delete(m.calls, callID)
}

// issue 签发 LiveKit room join token
func (m *Manager) issue(identity, room string) string {
	at := lkauth.NewAccessToken(m.apiKey, m.apiSecret)
	at.SetIdentity(identity).
		SetValidFor(24 * time.Hour)
	grant := &lkauth.VideoGrant{Room: room}
	at.SetVideoGrant(grant)
	jwt, err := at.ToJWT()
	if err != nil {
		return ""
	}
	return jwt
}
