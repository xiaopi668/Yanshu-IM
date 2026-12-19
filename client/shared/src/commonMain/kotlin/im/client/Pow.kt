package im.client

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * 内建人机验证：工作量证明（PoW）求解。
 *
 * 协议见服务端 cmd/logic/human.go：GET /v1/human/challenge 取一个挑战，
 * 客户端找一个 number 使 SHA256(salt + number) == challenge，把解打包成
 * base64url(JSON) 作为 turnstile_token 交回。全程纯 Kotlin、无第三方、无 WebView ——
 * 移动端 / 桌面 / Web 都能自动完成。
 */
internal object Sha256 {
    private val K = intArrayOf(
        0x428a2f98.toInt(), 0x71374491.toInt(), 0xb5c0fbcf.toInt(), 0xe9b5dba5.toInt(),
        0x3956c25b.toInt(), 0x59f111f1.toInt(), 0x923f82a4.toInt(), 0xab1c5ed5.toInt(),
        0xd807aa98.toInt(), 0x12835b01.toInt(), 0x243185be.toInt(), 0x550c7dc3.toInt(),
        0x72be5d74.toInt(), 0x80deb1fe.toInt(), 0x9bdc06a7.toInt(), 0xc19bf174.toInt(),
        0xe49b69c1.toInt(), 0xefbe4786.toInt(), 0x0fc19dc6.toInt(), 0x240ca1cc.toInt(),
        0x2de92c6f.toInt(), 0x4a7484aa.toInt(), 0x5cb0a9dc.toInt(), 0x76f988da.toInt(),
        0x983e5152.toInt(), 0xa831c66d.toInt(), 0xb00327c8.toInt(), 0xbf597fc7.toInt(),
        0xc6e00bf3.toInt(), 0xd5a79147.toInt(), 0x06ca6351.toInt(), 0x14292967.toInt(),
        0x27b70a85.toInt(), 0x2e1b2138.toInt(), 0x4d2c6dfc.toInt(), 0x53380d13.toInt(),
        0x650a7354.toInt(), 0x766a0abb.toInt(), 0x81c2c92e.toInt(), 0x92722c85.toInt(),
        0xa2bfe8a1.toInt(), 0xa81a664b.toInt(), 0xc24b8b70.toInt(), 0xc76c51a3.toInt(),
        0xd192e819.toInt(), 0xd6990624.toInt(), 0xf40e3585.toInt(), 0x106aa070.toInt(),
        0x19a4c116.toInt(), 0x1e376c08.toInt(), 0x2748774c.toInt(), 0x34b0bcb5.toInt(),
        0x391c0cb3.toInt(), 0x4ed8aa4a.toInt(), 0x5b9cca4f.toInt(), 0x682e6ff3.toInt(),
        0x748f82ee.toInt(), 0x78a5636f.toInt(), 0x84c87814.toInt(), 0x8cc70208.toInt(),
        0x90befffa.toInt(), 0xa4506ceb.toInt(), 0xbef9a3f7.toInt(), 0xc67178f2.toInt(),
    )

    private fun rotr(x: Int, n: Int): Int = (x ushr n) or (x shl (32 - n))

    fun hash(input: ByteArray): ByteArray {
        val h = intArrayOf(
            0x6a09e667.toInt(), 0xbb67ae85.toInt(), 0x3c6ef372.toInt(), 0xa54ff53a.toInt(),
            0x510e527f.toInt(), 0x9b05688c.toInt(), 0x1f83d9ab.toInt(), 0x5be0cd19.toInt(),
        )
        val bitLen = input.size.toLong() * 8
        val padLen = ((56 - (input.size + 1) % 64) + 64) % 64
        val msg = ByteArray(input.size + 1 + padLen + 8)
        input.copyInto(msg)
        msg[input.size] = 0x80.toByte()
        val tail = msg.size - 8
        for (i in 0 until 8) {
            msg[tail + i] = ((bitLen ushr (56 - 8 * i)) and 0xFF).toByte()
        }
        val w = IntArray(64)
        var p = 0
        while (p < msg.size) {
            for (i in 0 until 16) {
                val j = p + i * 4
                w[i] = ((msg[j].toInt() and 0xff) shl 24) or
                    ((msg[j + 1].toInt() and 0xff) shl 16) or
                    ((msg[j + 2].toInt() and 0xff) shl 8) or
                    (msg[j + 3].toInt() and 0xff)
            }
            for (i in 16 until 64) {
                val x = w[i - 15]
                val y = w[i - 2]
                val s0 = rotr(x, 7) xor rotr(x, 18) xor (x ushr 3)
                val s1 = rotr(y, 17) xor rotr(y, 19) xor (y ushr 10)
                w[i] = w[i - 16] + s0 + w[i - 7] + s1
            }
            var a = h[0]
            var b = h[1]
            var c = h[2]
            var d = h[3]
            var e = h[4]
            var f = h[5]
            var g = h[6]
            var hh = h[7]
            for (i in 0 until 64) {
                val s1 = rotr(e, 6) xor rotr(e, 11) xor rotr(e, 25)
                val ch = (e and f) xor (e.inv() and g)
                val t1 = hh + s1 + ch + K[i] + w[i]
                val s0 = rotr(a, 2) xor rotr(a, 13) xor rotr(a, 22)
                val maj = (a and b) xor (a and c) xor (b and c)
                val t2 = s0 + maj
                hh = g
                g = f
                f = e
                e = d + t1
                d = c
                c = b
                b = a
                a = t1 + t2
            }
            h[0] += a
            h[1] += b
            h[2] += c
            h[3] += d
            h[4] += e
            h[5] += f
            h[6] += g
            h[7] += hh
            p += 64
        }
        val out = ByteArray(32)
        for (i in 0 until 8) {
            out[i * 4] = (h[i] ushr 24).toByte()
            out[i * 4 + 1] = (h[i] ushr 16).toByte()
            out[i * 4 + 2] = (h[i] ushr 8).toByte()
            out[i * 4 + 3] = h[i].toByte()
        }
        return out
    }

    fun hex(bytes: ByteArray): String {
        val digits = "0123456789abcdef"
        val sb = StringBuilder(bytes.size * 2)
        for (b in bytes) {
            val v = b.toInt() and 0xff
            sb.append(digits[v ushr 4]).append(digits[v and 0x0f])
        }
        return sb.toString()
    }
}

/** 遍历 number ∈ [0, maxNumber]，找到 SHA256(salt + number) == challenge 的那个值；找不到返回 -1。 */
internal fun solvePowNumber(salt: String, challenge: String, maxNumber: Int): Int {
    val target = challenge.lowercase()
    for (n in 0..maxNumber) {
        if (Sha256.hex(Sha256.hash((salt + n.toString()).encodeToByteArray())) == target) return n
    }
    return -1
}

private const val B64_URL = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_"

internal fun base64UrlNoPad(bytes: ByteArray): String {
    val sb = StringBuilder((bytes.size * 4 + 2) / 3)
    var i = 0
    while (i + 2 < bytes.size) {
        val v = ((bytes[i].toInt() and 0xff) shl 16) or
            ((bytes[i + 1].toInt() and 0xff) shl 8) or
            (bytes[i + 2].toInt() and 0xff)
        sb.append(B64_URL[(v ushr 18) and 63]).append(B64_URL[(v ushr 12) and 63])
            .append(B64_URL[(v ushr 6) and 63]).append(B64_URL[v and 63])
        i += 3
    }
    when (bytes.size - i) {
        1 -> {
            val v = (bytes[i].toInt() and 0xff) shl 16
            sb.append(B64_URL[(v ushr 18) and 63]).append(B64_URL[(v ushr 12) and 63])
        }
        2 -> {
            val v = ((bytes[i].toInt() and 0xff) shl 16) or ((bytes[i + 1].toInt() and 0xff) shl 8)
            sb.append(B64_URL[(v ushr 18) and 63]).append(B64_URL[(v ushr 12) and 63])
                .append(B64_URL[(v ushr 6) and 63])
        }
    }
    return sb.toString()
}

/**
 * 取挑战并求解，返回可提交的 token（base64url(JSON)）。
 * 求解在 CPU 线程池里跑（Dispatchers.Default），不卡界面。
 */
suspend fun solvePowToken(apiBase: String): String {
    val api = im.client.api.Api(apiBase.trimEnd('/'))
    val c = api.humanChallenge()
    if (c.challenge.isBlank() || c.salt.isBlank()) error("人机验证挑战获取失败，请重试")
    return withContext(Dispatchers.Default) {
        val n = solvePowNumber(c.salt, c.challenge, c.maxnumber)
        if (n < 0) error("人机验证失败，请重试")
        val payload = buildJsonObject {
            put("salt", c.salt)
            put("challenge", c.challenge)
            put("signature", c.signature)
            put("number", n)
        }.toString()
        base64UrlNoPad(payload.encodeToByteArray())
    }
}
