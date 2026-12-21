package com.github.darmoise.lictor.core

import java.math.BigInteger
import java.security.MessageDigest

/**
 * Ed25519 signature verification (RFC 8032) on BigInteger.
 *
 * Android before API 33 has no system Ed25519, so the library carries this small verifier. The same code
 * path is used on every API level. Only public data is processed (public key, message, signature), so
 * constant-time arithmetic is not needed.
 *
 * The check is the same as in Go's crypto/ed25519: S must be below the group order, the encoded
 * [S]B - [k]A is compared with the bytes of R (R itself is not decoded), no cofactor is applied.
 */
internal object Ed25519 {
    private val P: BigInteger = BigInteger.ONE.shiftLeft(255).subtract(BigInteger.valueOf(19))
    private val L: BigInteger = BigInteger.ONE.shiftLeft(252).add(BigInteger("27742317777372353535851937790883648493"))
    private val D: BigInteger = BigInteger.valueOf(-121665).multiply(BigInteger.valueOf(121666).modInverse(P)).mod(P)
    private val D2: BigInteger = D.shiftLeft(1).mod(P)
    private val SQRT_M1: BigInteger = BigInteger.valueOf(2).modPow(P.subtract(BigInteger.ONE).shiftRight(2), P)
    private val BASE: Point

    /** Extended homogeneous coordinates (X : Y : Z : T), T = XY/Z. */
    private class Point(val x: BigInteger, val y: BigInteger, val z: BigInteger, val t: BigInteger)

    private val IDENTITY = Point(BigInteger.ZERO, BigInteger.ONE, BigInteger.ONE, BigInteger.ZERO)

    init {
        val by = BigInteger.valueOf(4).multiply(BigInteger.valueOf(5).modInverse(P)).mod(P)
        BASE = decodePoint(littleEndian(by, 32))!!
    }

    /** True when [publicKey] is 32 bytes that decode to a point on the curve. */
    fun isValidPublicKey(publicKey: ByteArray): Boolean = publicKey.size == 32 && decodePoint(publicKey) != null

    fun verify(publicKey: ByteArray, message: ByteArray, signature: ByteArray): Boolean {
        if (publicKey.size != 32 || signature.size != 64) return false
        val s = fromLittleEndian(signature, 32, 32)
        if (s >= L) return false
        val a = decodePoint(publicKey) ?: return false
        val sha = MessageDigest.getInstance("SHA-512")
        sha.update(signature, 0, 32)
        sha.update(publicKey)
        sha.update(message)
        val k = fromLittleEndian(sha.digest(), 0, 64).mod(L)
        // R' = [S]B + [k](-A)
        val negA = Point(a.x.negate().mod(P), a.y, a.z, a.t.negate().mod(P))
        val r = doubleScalarMul(s, BASE, k, negA)
        return MessageDigest.isEqual(encodePoint(r), signature.copyOfRange(0, 32))
    }

    private fun add(p: Point, q: Point): Point {
        val a = p.y.subtract(p.x).multiply(q.y.subtract(q.x)).mod(P)
        val b = p.y.add(p.x).multiply(q.y.add(q.x)).mod(P)
        val c = p.t.multiply(D2).multiply(q.t).mod(P)
        val d = p.z.shiftLeft(1).multiply(q.z).mod(P)
        val e = b.subtract(a)
        val f = d.subtract(c)
        val g = d.add(c)
        val h = b.add(a)
        return Point(e.multiply(f).mod(P), g.multiply(h).mod(P), f.multiply(g).mod(P), e.multiply(h).mod(P))
    }

    /** [s1]p1 + [s2]p2 by the simultaneous double-and-add method. */
    private fun doubleScalarMul(s1: BigInteger, p1: Point, s2: BigInteger, p2: Point): Point {
        val both = add(p1, p2)
        var acc = IDENTITY
        for (i in maxOf(s1.bitLength(), s2.bitLength()) - 1 downTo 0) {
            acc = add(acc, acc)
            val b1 = s1.testBit(i)
            val b2 = s2.testBit(i)
            if (b1 && b2) acc = add(acc, both) else if (b1) acc = add(acc, p1) else if (b2) acc = add(acc, p2)
        }
        return acc
    }

    private fun encodePoint(p: Point): ByteArray {
        val zInv = p.z.modInverse(P)
        val x = p.x.multiply(zInv).mod(P)
        val y = p.y.multiply(zInv).mod(P)
        val out = littleEndian(y, 32)
        if (x.testBit(0)) out[31] = (out[31].toInt() or 0x80).toByte()
        return out
    }

    private fun decodePoint(enc: ByteArray): Point? {
        if (enc.size != 32) return null
        val sign = (enc[31].toInt() and 0x80) != 0
        val copy = enc.copyOf()
        copy[31] = (copy[31].toInt() and 0x7f).toByte()
        val y = fromLittleEndian(copy, 0, 32)
        if (y >= P) return null
        val y2 = y.multiply(y).mod(P)
        val u = y2.subtract(BigInteger.ONE).mod(P)
        val v = D.multiply(y2).add(BigInteger.ONE).mod(P)
        val x2 = u.multiply(v.modInverse(P)).mod(P)
        var x = x2.modPow(P.add(BigInteger.valueOf(3)).shiftRight(3), P)
        if (x.multiply(x).mod(P) != x2) x = x.multiply(SQRT_M1).mod(P)
        if (x.multiply(x).mod(P) != x2) return null
        if (x.signum() == 0 && sign) return null
        if (x.testBit(0) != sign) x = P.subtract(x)
        return Point(x, y, BigInteger.ONE, x.multiply(y).mod(P))
    }

    private fun fromLittleEndian(b: ByteArray, off: Int, len: Int): BigInteger {
        val be = ByteArray(len)
        for (i in 0 until len) be[len - 1 - i] = b[off + i]
        return BigInteger(1, be)
    }

    private fun littleEndian(v: BigInteger, len: Int): ByteArray {
        val out = ByteArray(len)
        val be = v.toByteArray()
        // be is big-endian, possibly with a leading sign byte; copy from the tail.
        var i = 0
        var j = be.size - 1
        while (j >= 0 && i < len) {
            out[i++] = be[j--]
        }
        return out
    }
}
