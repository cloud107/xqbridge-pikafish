package com.local.xqbridge

import java.security.SecureRandom

/**
 * 16-round QQ TEA-CBC implementation matching Tiantian Xiangqi H5 `TEAUtils.ts`.
 */
object TeaCipher {

    private const val DELTA = 0x9E3779B9u
    private const val ROUNDS = 16
    private val rng = SecureRandom()

    private fun readU32BE(buf: ByteArray, off: Int): UInt {
        return ((buf[off].toInt() and 0xFF).toUInt() shl 24) or
            ((buf[off + 1].toInt() and 0xFF).toUInt() shl 16) or
            ((buf[off + 2].toInt() and 0xFF).toUInt() shl 8) or
            (buf[off + 3].toInt() and 0xFF).toUInt()
    }

    private fun writeU32BE(buf: ByteArray, off: Int, v: UInt) {
        buf[off] = (v shr 24).toByte()
        buf[off + 1] = (v shr 16).toByte()
        buf[off + 2] = (v shr 8).toByte()
        buf[off + 3] = v.toByte()
    }

    private fun encBlock(inp: ByteArray, inOff: Int, key: ByteArray, out: ByteArray, outOff: Int) {
        var v0 = readU32BE(inp, inOff)
        var v1 = readU32BE(inp, inOff + 4)
        val k0 = readU32BE(key, 0)
        val k1 = readU32BE(key, 4)
        val k2 = readU32BE(key, 8)
        val k3 = readU32BE(key, 12)
        var sum = 0u
        repeat(ROUNDS) {
            sum += DELTA
            v0 += ((v1 shl 4) + k0) xor (v1 + sum) xor ((v1 shr 5) + k1)
            v1 += ((v0 shl 4) + k2) xor (v0 + sum) xor ((v0 shr 5) + k3)
        }
        writeU32BE(out, outOff, v0)
        writeU32BE(out, outOff + 4, v1)
    }

    private fun decBlock(inp: ByteArray, inOff: Int, key: ByteArray, out: ByteArray, outOff: Int) {
        var v0 = readU32BE(inp, inOff)
        var v1 = readU32BE(inp, inOff + 4)
        val k0 = readU32BE(key, 0)
        val k1 = readU32BE(key, 4)
        val k2 = readU32BE(key, 8)
        val k3 = readU32BE(key, 12)
        var sum = DELTA shl 4
        repeat(ROUNDS) {
            v1 -= ((v0 shl 4) + k2) xor (v0 + sum) xor ((v0 shr 5) + k3)
            v0 -= ((v1 shl 4) + k0) xor (v1 + sum) xor ((v1 shr 5) + k1)
            sum -= DELTA
        }
        writeU32BE(out, outOff, v0)
        writeU32BE(out, outOff + 4, v1)
    }

    fun encrypt(plain: ByteArray, key: ByteArray): ByteArray {
        require(key.size == 16) { "TEA key must be 16 bytes" }
        var pad = (plain.size + 1 + 2 + 7) % 8
        if (pad != 0) pad = 8 - pad
        val totalLen = 1 + pad + 2 + plain.size + 7
        val padded = ByteArray(totalLen)
        val randHeader = ByteArray(1 + pad + 2)
        rng.nextBytes(randHeader)
        padded[0] = ((randHeader[0].toInt() and 0xF8) or (pad and 0x07)).toByte()
        System.arraycopy(randHeader, 1, padded, 1, pad + 2)
        System.arraycopy(plain, 0, padded, 1 + pad + 2, plain.size)
        // Last 7 bytes remain 0

        val out = ByteArray(totalLen)
        val prevPlain = ByteArray(8)
        val prevCipher = ByteArray(8)
        val xored = ByteArray(8)
        val enc = ByteArray(8)

        var off = 0
        while (off < totalLen) {
            for (i in 0 until 8) {
                xored[i] = (padded[off + i].toInt() xor prevCipher[i].toInt()).toByte()
            }
            encBlock(xored, 0, key, enc, 0)
            for (i in 0 until 8) {
                val c = (enc[i].toInt() xor prevPlain[i].toInt()).toByte()
                out[off + i] = c
                prevPlain[i] = xored[i]
                prevCipher[i] = c
            }
            off += 8
        }
        return out
    }

    fun decrypt(cipher: ByteArray, key: ByteArray): ByteArray {
        require(key.size == 16) { "TEA key must be 16 bytes" }
        if (cipher.size < 16 || cipher.size % 8 != 0) {
            throw IllegalArgumentException("Invalid TEA ciphertext length: ${cipher.size}")
        }
        val plain = ByteArray(cipher.size)
        val prevPlain = ByteArray(8)
        val prevCipher = ByteArray(8)
        val xored = ByteArray(8)
        val dec = ByteArray(8)

        var off = 0
        while (off < cipher.size) {
            for (i in 0 until 8) {
                xored[i] = (cipher[off + i].toInt() xor prevPlain[i].toInt()).toByte()
            }
            decBlock(xored, 0, key, dec, 0)
            for (i in 0 until 8) {
                plain[off + i] = (dec[i].toInt() xor prevCipher[i].toInt()).toByte()
                prevPlain[i] = dec[i]
                prevCipher[i] = cipher[off + i]
            }
            off += 8
        }

        val pad = plain[0].toInt() and 0x07
        val start = 1 + pad + 2
        val end = plain.size - 7
        if (start > end) throw IllegalArgumentException("TEA decrypt invalid header pad")
        for (i in end until plain.size) {
            if (plain[i].toInt() != 0) {
                throw IllegalArgumentException("TEA decrypt zero-padding check failed")
            }
        }
        return plain.copyOfRange(start, end)
    }

    fun makeUinKey(uin: Long): ByteArray {
        val key = ByteArray(16)
        val ascii = uin.toString().toByteArray(Charsets.US_ASCII)
        val len = minOf(ascii.size, 16)
        System.arraycopy(ascii, 0, key, 0, len)
        return key
    }
}
