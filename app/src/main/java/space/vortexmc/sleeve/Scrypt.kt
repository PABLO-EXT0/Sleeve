package space.vortexmc.sleeve

import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

// scrypt (RFC 7914), for the PIN of an album that can be copied off the phone. Each guess needs a lot of memory, which is what
// makes guessing on many processors at once expensive. Android has no scrypt of its own. ScryptTest checks the RFC's examples.

/** [n] is a power of two. It takes 128 * [r] * [n] bytes of memory. [password] must not be empty. */
fun scrypt(password: ByteArray, salt: ByteArray, n: Int, r: Int, p: Int, length: Int): ByteArray {
    require(n > 1 && n and (n - 1) == 0 && r > 0 && p > 0)
    val words = 32 * r
    val b = pbkdf2(password, salt, p * words * 4)
    val x = IntArray(words)
    val y = IntArray(words)
    val v = IntArray(words * n)
    for (lane in 0 until p) {
        val from = lane * words * 4
        for (i in 0 until words) x[i] = (0..3).fold(0) { a, k -> a or ((b[from + i * 4 + k].toInt() and 0xFF) shl (8 * k)) }
        for (i in 0 until n) { x.copyInto(v, i * words); mix(x, y, r) }
        repeat(n) {
            val j = (x[words - 16] and (n - 1)) * words
            for (k in 0 until words) x[k] = x[k] xor v[j + k]
            mix(x, y, r)
        }
        for (i in 0 until words) for (k in 0..3) b[from + i * 4 + k] = (x[i] ushr (8 * k)).toByte()
    }
    return pbkdf2(password, b, length).also { b.fill(0); x.fill(0); y.fill(0); v.fill(0) }
}

/** BlockMix: [x] in, [x] out, with [y] to work in. */
private fun mix(x: IntArray, y: IntArray, r: Int) {
    val t = IntArray(16)
    x.copyInto(t, 0, (2 * r - 1) * 16, 2 * r * 16)
    for (i in 0 until 2 * r) {
        for (k in 0 until 16) t[k] = t[k] xor x[i * 16 + k]
        salsa(t)
        // Even blocks go to the first half, odd ones to the second.
        t.copyInto(y, (i / 2 + (i and 1) * r) * 16)
    }
    y.copyInto(x)
}

private fun salsa(b: IntArray) {
    var x0 = b[0]; var x1 = b[1]; var x2 = b[2]; var x3 = b[3]; var x4 = b[4]; var x5 = b[5]; var x6 = b[6]; var x7 = b[7]
    var x8 = b[8]; var x9 = b[9]; var x10 = b[10]; var x11 = b[11]; var x12 = b[12]; var x13 = b[13]; var x14 = b[14]; var x15 = b[15]
    fun turn(v: Int, by: Int) = Integer.rotateLeft(v, by)
    repeat(4) {
        x4 = x4 xor turn(x0 + x12, 7); x8 = x8 xor turn(x4 + x0, 9); x12 = x12 xor turn(x8 + x4, 13); x0 = x0 xor turn(x12 + x8, 18)
        x9 = x9 xor turn(x5 + x1, 7); x13 = x13 xor turn(x9 + x5, 9); x1 = x1 xor turn(x13 + x9, 13); x5 = x5 xor turn(x1 + x13, 18)
        x14 = x14 xor turn(x10 + x6, 7); x2 = x2 xor turn(x14 + x10, 9); x6 = x6 xor turn(x2 + x14, 13); x10 = x10 xor turn(x6 + x2, 18)
        x3 = x3 xor turn(x15 + x11, 7); x7 = x7 xor turn(x3 + x15, 9); x11 = x11 xor turn(x7 + x3, 13); x15 = x15 xor turn(x11 + x7, 18)
        x1 = x1 xor turn(x0 + x3, 7); x2 = x2 xor turn(x1 + x0, 9); x3 = x3 xor turn(x2 + x1, 13); x0 = x0 xor turn(x3 + x2, 18)
        x6 = x6 xor turn(x5 + x4, 7); x7 = x7 xor turn(x6 + x5, 9); x4 = x4 xor turn(x7 + x6, 13); x5 = x5 xor turn(x4 + x7, 18)
        x11 = x11 xor turn(x10 + x9, 7); x8 = x8 xor turn(x11 + x10, 9); x9 = x9 xor turn(x8 + x11, 13); x10 = x10 xor turn(x9 + x8, 18)
        x12 = x12 xor turn(x15 + x14, 7); x13 = x13 xor turn(x12 + x15, 9); x14 = x14 xor turn(x13 + x12, 13); x15 = x15 xor turn(x14 + x13, 18)
    }
    b[0] += x0; b[1] += x1; b[2] += x2; b[3] += x3; b[4] += x4; b[5] += x5; b[6] += x6; b[7] += x7
    b[8] += x8; b[9] += x9; b[10] += x10; b[11] += x11; b[12] += x12; b[13] += x13; b[14] += x14; b[15] += x15
}

/** PBKDF2 with HMAC-SHA256 and one round, which is all scrypt asks for. */
private fun pbkdf2(password: ByteArray, salt: ByteArray, length: Int): ByteArray {
    val mac = Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(password, "HmacSHA256")) }
    val out = ByteArray(length)
    var block = 1
    while ((block - 1) * 32 < length) {
        mac.update(salt)
        val part = mac.doFinal(byteArrayOf((block ushr 24).toByte(), (block ushr 16).toByte(), (block ushr 8).toByte(), block.toByte()))
        part.copyInto(out, (block - 1) * 32, 0, minOf(32, length - (block - 1) * 32))
        block++
    }
    return out
}
