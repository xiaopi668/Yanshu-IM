package im.client

import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * 内建人机验证的 SHA-256 / PoW 求解。
 *
 * SHA-256 是手写的（commonMain 没有 java.security.MessageDigest，Wasm 也没有）——
 * 用标准测试向量钉住；PoW 求解则用一条已知解验证能在解空间里找到它。
 */
class PowTest {

    @Test
    fun sha256KnownVectors() {
        assertEquals(
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
            Sha256.hex(Sha256.hash("abc".encodeToByteArray())),
        )
        assertEquals(
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",
            Sha256.hex(Sha256.hash(ByteArray(0))),
        )
        // 56 字节：正好落在「补 1 字节 + 8 字节长度」的边界上
        assertEquals(
            "248d6a61d20638b8e5c026930c3e6039a33ce45964ff2167f6ecedd419db06c1",
            Sha256.hex(Sha256.hash("abcdbcdecdefdefgefghfghighijhijkijkljklmklmnlmnomnopnopq".encodeToByteArray())),
        )
    }

    @Test
    fun solvesPowChallenge() {
        val salt = "abc123.1700000000"
        val target = 4321
        val challenge = Sha256.hex(Sha256.hash((salt + target).encodeToByteArray()))
        assertEquals(target, solvePowNumber(salt, challenge, 100_000))
    }

    @Test
    fun base64UrlHasNoPadding() {
        assertEquals("aGVsbG8", base64UrlNoPad("hello".encodeToByteArray()))
        assertEquals("YQ", base64UrlNoPad("a".encodeToByteArray()))
        assertEquals("aGk", base64UrlNoPad("hi".encodeToByteArray()))
        assertEquals("-_8", base64UrlNoPad(byteArrayOf(0xfb.toByte(), 0xff.toByte())))
        assertEquals("", base64UrlNoPad(ByteArray(0)))
    }
}
