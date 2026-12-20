package im.client

import im.client.call.CallMediaExtras
import im.client.net.ImConnection
import im.client.proto.CallEventType
import im.client.proto.CallSignalData
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import kotlin.random.Random

enum class CallState {
    Idle,        // 空闲
    RingingOut,  // 主叫响铃中
    RingingIn,   // 被叫响铃中
    InCall,      // 通话中（已拿 LiveKit token）
}

/** 媒体面（LiveKit）连接状态，与信令状态分开：信令通了不代表声音通了 */
enum class CallMediaState {
    None,         // 还没进通话
    Connecting,   // 正在入会 / 申请麦克风
    Connected,    // 已入会，麦克风已打开
    Failed,       // 入会失败（权限被拒、连不上、地址没配…）
    Unsupported,  // 该平台没有媒体实现
}

data class CallUiState(
    val state: CallState = CallState.Idle,
    val callId: String = "",
    val peerUid: String = "",
    val roomName: String = "",
    val livekitToken: String = "",
    val video: Boolean = true,
    val media: CallMediaState = CallMediaState.None,
    val mediaError: String = "",
    val muted: Boolean = false,
    /** 本端摄像头是否打开（仅 videoSupported 的平台有意义） */
    val videoOn: Boolean = false,
    /** 群聊通话：所属群会话 ID；空串 = 1v1 通话 */
    val conversationId: String = "",
) {
    val isGroup: Boolean get() = conversationId.isNotEmpty()
}

/**
 * 通话控制器：封装信令状态机；媒体面通过 onConnected 回调交给各平台 WebRTC 实现。
 */
class CallController(
    val connection: ImConnection,
    internal var myUid: String,
    private val scope: kotlinx.coroutines.CoroutineScope = kotlinx.coroutines.CoroutineScope(SupervisorJob()),
    /** 媒体面实现：Web=livekit-client，桌面/Android 暂不支持 */
    private val media: im.client.call.MediaSession = im.client.call.createMediaSession(),
) {
    private val _state = MutableStateFlow(CallUiState())
    val uiState: StateFlow<CallUiState> = _state

    /** LiveKit SFU 地址（来自 site-config 的 livekit_url），登录后由界面层赋值 */
    var livekitUrl: String = ""

    /** 当前平台是否支持通话媒体（UI 据此提示，而不是假装在通话） */
    val mediaSupported: Boolean get() = media.supported

    /** 当前平台是否支持视频画面（目前仅 Web） */
    val videoSupported: Boolean get() = media.videoSupported

    /**
     * 交给 UI 的媒体面句柄：只用于回传「视频画面该摆在哪」。
     * 不把 setVideoEnabled/setMuted 暴露给 UI —— 那些必须走 CallController 的状态机。
     */
    fun mediaSessionForUi(): im.client.call.MediaSession = media

    /** 保留给外部的观察钩子（统计/提示用）；媒体接入已由 media 接管 */
    var onSessionReady: suspend (roomName: String, token: String) -> Unit = { _, _ -> }
    var onCallEnded: suspend () -> Unit = {}

    private var pollJob: Job? = null

    init {
        // 媒体层在通话中途坏掉（侧车崩溃 / 网络彻底断）：如实置为失败，
        // 不要停在「已接通」让人对着无声界面。
        media.setOnBroken { reason ->
            val cur = _state.value
            if (cur.state == CallState.InCall) {
                _state.value = cur.copy(
                    media = CallMediaState.Failed,
                    mediaError = reason.ifBlank { "通话媒体层已断开" },
                )
            }
        }
        connection.callSignals.onEach { sig: im.client.proto.CallSignalData -> scope.launch { handleSignal(sig) } }.launchIn(scope)
        // 响铃超时轮询（服务端 60s 清理，客户端也本地计时）
        pollJob = scope.launch {
            while (true) {
                delay(5_000)
                val s = _state.value
                if (s.state == CallState.RingingIn || s.state == CallState.RingingOut) {
                    // 服务端 60s 会发 timeout；本地无 token 则忽略，靠服务端 TIMEOUT 推送
                }
            }
        }
    }

    fun startCall(peerUid: String, video: Boolean = true) {
        val callId = genCallId()
        _state.value = CallUiState(state = CallState.RingingOut, callId = callId, peerUid = peerUid, video = video)
        scope.launch {
            connection.sendCallSignal(
                CallSignalData(callId = callId, event = CallEventType.Invite, text = peerUid)
            )
        }
        // 本地 65s 兜底超时
        scope.launch {
            delay(65_000)
            if (_state.value.callId == callId && _state.value.state == CallState.RingingOut) {
                cancelCall()
            }
        }
    }

    /**
     * 群聊通话：邀请群成员加入多人群通话。
     *
     * 信令复用 1v1 的 CallSignal，只是多带一个 conversationId（群会话 ID）。服务端按
     * callId 建/加入该群的群通话会话，并立刻给发起人回 ACCEPT（带房间 + token）——
     * 其余成员接听后各自拿到 token 进同一个 LiveKit 房间；任何一个人离开不影响别人。
     */
    fun startGroupCall(conversationId: String, video: Boolean = false) {
        val callId = genCallId()
        _state.value = CallUiState(
            state = CallState.RingingOut, callId = callId,
            conversationId = conversationId, video = video,
        )
        scope.launch {
            connection.sendCallSignal(
                CallSignalData(callId = callId, event = CallEventType.Invite, conversationId = conversationId)
            )
        }
        // 65s 没等到服务端的 ACCEPT（服务端不可达）：按取消收尾，不能一直卡在「发起中」
        scope.launch {
            delay(65_000)
            val s = _state.value
            if (s.callId == callId && s.conversationId.isNotEmpty() && s.state == CallState.RingingOut) {
                connection.sendCallSignal(
                    CallSignalData(
                        callId = callId, event = CallEventType.Cancel,
                        conversationId = conversationId,
                    )
                )
                _state.value = CallUiState()
            }
        }
    }

    fun acceptCall() {
        val s = _state.value
        if (s.state != CallState.RingingIn) return
        scope.launch {
            connection.sendCallSignal(
                CallSignalData(callId = s.callId, event = CallEventType.Accept, conversationId = s.conversationId)
            )
        }
    }

    fun rejectCall() {
        val s = _state.value
        if (s.state != CallState.RingingIn) return
        scope.launch {
            connection.sendCallSignal(
                CallSignalData(callId = s.callId, event = CallEventType.Reject, conversationId = s.conversationId)
            )
        }
        _state.value = CallUiState()
    }

    fun cancelCall() {
        val s = _state.value
        if (s.state != CallState.RingingOut) return
        scope.launch {
            connection.sendCallSignal(
                CallSignalData(
                    callId = s.callId, event = CallEventType.Cancel,
                    text = s.peerUid, conversationId = s.conversationId,
                )
            )
        }
        _state.value = CallUiState()
    }

    fun hangUp() {
        val s = _state.value
        if (s.state == CallState.InCall) {
            scope.launch {
                connection.sendCallSignal(
                    CallSignalData(
                        callId = s.callId, event = CallEventType.Hangup,
                        conversationId = s.conversationId,
                    )
                )
                onCallEnded()
            }
        }
        teardownMedia()
        _state.value = CallUiState()
    }

    /**
     * 开关本端摄像头。
     *
     * 设计：通话默认语音，任一方可以随时开摄像头；对端「收到视频轨就渲染」，
     * 因此不需要在信令里传递「这是视频通话」——省掉一次协议改动，
     * 也符合「中途开视频」的真实使用习惯。
     */
    fun setVideoEnabled(on: Boolean) {
        val s = _state.value
        if (s.state != CallState.InCall || !media.videoSupported) return
        runCatching { media.setVideoEnabled(on) }
        _state.value = s.copy(videoOn = on)
    }

    fun toggleVideo() = setVideoEnabled(!_state.value.videoOn)

    /**
     * 该端是否支持前后摄像头切换（UI 据此决定显不显示「翻转」）。
     *
     * 与 [videoSupported] 同源：能力在媒体面，UI 只在它上面做展示，
     * 不自己猜平台（KMP 里没有 `if (isAndroid)` 这种开关）。
     */
    val cameraSwitchSupported: Boolean get() = media.cameraSwitchSupported

    /**
     * 切换前后摄像头。**只做转发**，不在这里维护媒体状态机（AGENT.md §3.4 第 1 条）。
     *
     * 结果不通过 [CallUiState] 回填：切换是否真的发生、为什么没发生，
     * 由媒体面写进 [CallMediaExtras.cameraSwitchHint]（人话），界面读那里就够了。
     *
     * 为什么包在 `scope.launch` 里：媒体面是 suspend（Web 要重新协商、Android 要重开采集器），
     * 同步调用会把 UI 线程卡住；点一下按钮的语义本来就是「发出去」。
     */
    fun switchCamera() {
        val s = _state.value
        if (s.state != CallState.InCall || !media.cameraSwitchSupported) return
        // 失败原因由媒体面写进 CallMediaExtras.cameraSwitchHint（人话），这里不重复报错
        scope.launch { runCatching { media.switchCamera() } }
    }

    /**
     * 本地预览镜像开关（只影响本地预览，不影响发布出去的流）。
     *
     * 当前值从 [CallMediaExtras.mirrorOn] 读，而不是在 [CallUiState] 里再存一份：
     * 默认值（前摄镜像/后摄不镜像）是媒体面按摄像头位置定的，存两份必然对不上。
     */
    fun toggleMirror() {
        val s = _state.value
        if (s.state != CallState.InCall) return
        runCatching { media.setLocalMirror(!CallMediaExtras.mirrorOn.value) }
    }

    /** 静音 / 取消静音（只在通话中有效） */
    fun toggleMute() {
        val s = _state.value
        if (s.state != CallState.InCall) return
        val next = !s.muted
        media.setMuted(next)
        _state.value = s.copy(muted = next)
    }

    /**
     * 释放媒体资源：离开房间、关掉麦克风。
     * 所有「通话结束」的路径都必须经过这里，否则麦克风指示灯会一直亮着。
     */
    private fun teardownMedia() {
        scope.launch { runCatching { media.leave() } }
    }

    internal suspend fun handleSignal(sig: CallSignalData) {
        when (sig.event) {
            CallEventType.Invite -> {
                if (sig.conversationId.isNotEmpty()) {
                    // 群聊通话邀请：任何群成员都可以接听，互不影响
                    _state.value = CallUiState(
                        state = CallState.RingingIn,
                        callId = sig.callId,
                        peerUid = sig.text,
                        conversationId = sig.conversationId,
                    )
                    // 群来电没有服务端超时（发起人不取消就一直有效）：本地 60s 后自动收掉响铃界面
                    scope.launch {
                        delay(60_000)
                        val cur = _state.value
                        if (cur.state == CallState.RingingIn && cur.callId == sig.callId) _state.value = CallUiState()
                    }
                } else {
                    // 被叫：响铃
                    _state.value = CallUiState(
                        state = CallState.RingingIn,
                        callId = sig.callId,
                        peerUid = sig.text,
                    )
                }
            }
            CallEventType.Accept -> {
                // 主叫/被叫都会收到（带各自的 token）
                val prev = _state.value
                // 平台不支持 / 地址没配：如实告知，不要停在"看起来在通话"的状态
                if (!media.supported) {
                    _state.value = prev.copy(
                        state = CallState.InCall,
                        roomName = sig.roomName,
                        livekitToken = sig.livekitToken,
                        media = CallMediaState.Unsupported,
                        mediaError = "该平台暂不支持通话（仅 Web 端可用）",
                    )
                    return
                }
                if (livekitUrl.isBlank()) {
                    _state.value = prev.copy(
                        state = CallState.InCall,
                        roomName = sig.roomName,
                        livekitToken = sig.livekitToken,
                        media = CallMediaState.Failed,
                        mediaError = "服务端未配置通话地址（livekit_url）",
                    )
                    return
                }
                _state.value = prev.copy(
                    // 采用服务端下发的 callId：1v1 发起时主叫本地生成的 id 与服务端的不一定相同，
                    // 不 adopt 的话后续 Hangup/Cancel 带的 id 对不上服务端会话（群通话同理）
                    callId = sig.callId.ifEmpty { prev.callId },
                    state = CallState.InCall,
                    roomName = sig.roomName,
                    livekitToken = sig.livekitToken,
                    media = CallMediaState.Connecting,
                    mediaError = "",
                )
                onSessionReady(sig.roomName, sig.livekitToken)
                scope.launch {
                    val r = media.join(livekitUrl, sig.livekitToken)
                    val cur = _state.value
                    if (cur.state != CallState.InCall) {
                        // 期间已挂断（本机挂断 / 对端 Hangup / 通知栏挂断 / 媒体自身请求收尾）：
                        // 结果丢弃，但**这一轮已经连上来的房间与麦克风要显式收掉**。
                        // 只靠挂断那次 leave() 挡不住它：leave 先到时 Android 侧只能置「已请求离开」，
                        // 若 join 在其后进入（或刚好跨过复位点），麦克风会一直开着直到下一轮信令。
                        runCatching { media.leave() }
                        return@launch
                    }
                    _state.value = cur.copy(
                        media = if (r.isSuccess) CallMediaState.Connected else CallMediaState.Failed,
                        mediaError = r.exceptionOrNull()?.message ?: "",
                    )
                    // 视频通话：入会成功后再开摄像头。
                    // 摄像头权限被拒只会让画面没有，不该把已经接通的声音一起判失败。
                    if (r.isSuccess && cur.video && media.videoSupported) {
                        runCatching { media.setVideoEnabled(true) }
                        _state.value = _state.value.copy(videoOn = true)
                    }
                }
            }
            CallEventType.Reject -> {
                // 群通话：某一个人拒绝不影响本端（服务端也不会转发 Reject）
                if (_state.value.conversationId.isNotEmpty()) return
                onCallEnded()
                teardownMedia()
                _state.value = CallUiState()
            }
            CallEventType.Cancel -> {
                // 整场通话被取消（1v1 的取消 / 群通话发起人取消 / 群通话没人了）
                onCallEnded()
                teardownMedia()
                _state.value = CallUiState()
            }
            CallEventType.Hangup -> {
                // 群通话：其他人挂断/离开不结束本端通话，继续留在房间里
                if (_state.value.conversationId.isNotEmpty()) return
                onCallEnded()
                teardownMedia()
                _state.value = CallUiState()
            }
            CallEventType.Timeout, CallEventType.Busy -> {
                onCallEnded()
                teardownMedia()
                _state.value = CallUiState()
            }
        }
    }

    private fun genCallId(): String =
        (0 until 12).joinToString("") { "0123456789abcdef"[Random.nextInt(16)].toString() }
}
