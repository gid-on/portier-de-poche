package fr.cabinet.porte.nuki

/**
 * Les fonctions de chiffrement « NaCl » exigées par la serrure Nuki (doc Nuki BLE API v2.3.1, §4) :
 *  - dh1  : crypto_scalarmult_curve25519
 *  - kdf1 : crypto_core_hsalsa20 (clé zéro, constante "expand 32-byte k")
 *  - e1   : crypto_secretbox_xsalsa20poly1305
 *
 * Traduction directe en Kotlin de TweetNaCl (D. J. Bernstein et al., domaine public),
 * sans aucune bibliothèque externe. Vérifiée par les tests unitaires avec les exemples
 * officiels de la documentation Nuki (NukiCryptoTest).
 */
object NaCl {

    // ------------------------------------------------------------------ Salsa20 / HSalsa20

    private val SIGMA = "expand 32-byte k".toByteArray(Charsets.US_ASCII)

    private fun rotl(x: Int, c: Int) = (x shl c) or (x ushr (32 - c))

    private fun ld32(x: ByteArray, o: Int): Int =
        (x[o].toInt() and 0xff) or ((x[o + 1].toInt() and 0xff) shl 8) or
            ((x[o + 2].toInt() and 0xff) shl 16) or ((x[o + 3].toInt() and 0xff) shl 24)

    private fun st32(x: ByteArray, o: Int, u: Int) {
        var v = u
        for (i in 0..3) { x[o + i] = v.toByte(); v = v ushr 8 }
    }

    /** Cœur Salsa20 (h = false) ou HSalsa20 (h = true). */
    private fun core(out: ByteArray, inp: ByteArray, k: ByteArray, c: ByteArray, h: Boolean) {
        val w = IntArray(16); val x = IntArray(16); val y = IntArray(16); val t = IntArray(4)
        for (i in 0..3) {
            x[5 * i] = ld32(c, 4 * i)
            x[1 + i] = ld32(k, 4 * i)
            x[6 + i] = ld32(inp, 4 * i)
            x[11 + i] = ld32(k, 16 + 4 * i)
        }
        for (i in 0..15) y[i] = x[i]
        for (i in 0 until 20) {
            for (j in 0..3) {
                for (m in 0..3) t[m] = x[(5 * j + 4 * m) % 16]
                t[1] = t[1] xor rotl(t[0] + t[3], 7)
                t[2] = t[2] xor rotl(t[1] + t[0], 9)
                t[3] = t[3] xor rotl(t[2] + t[1], 13)
                t[0] = t[0] xor rotl(t[3] + t[2], 18)
                for (m in 0..3) w[4 * j + (j + m) % 4] = t[m]
            }
            for (m in 0..15) x[m] = w[m]
        }
        if (h) {
            for (i in 0..15) x[i] += y[i]
            for (i in 0..3) {
                x[5 * i] -= ld32(c, 4 * i)
                x[6 + i] -= ld32(inp, 4 * i)
            }
            for (i in 0..3) {
                st32(out, 4 * i, x[5 * i])
                st32(out, 16 + 4 * i, x[6 + i])
            }
        } else {
            for (i in 0..15) st32(out, 4 * i, x[i] + y[i])
        }
    }

    /** kdf1 : crypto_core_hsalsa20(k, _0, s, sigma). */
    fun hsalsa20(input16: ByteArray, key32: ByteArray): ByteArray {
        val out = ByteArray(32)
        core(out, input16, key32, SIGMA, true)
        return out
    }

    /** XOR de m avec le flux Salsa20 (nonce de 8 octets). */
    private fun salsa20Xor(m: ByteArray, n8: ByteArray, k: ByteArray): ByteArray {
        val c = ByteArray(m.size)
        val z = ByteArray(16)
        for (i in 0..7) z[i] = n8[i]
        val x = ByteArray(64)
        var off = 0
        var b = m.size
        while (b > 0) {
            core(x, z, k, SIGMA, false)
            val n = minOf(64, b)
            for (i in 0 until n) c[off + i] = (m[off + i].toInt() xor x[i].toInt()).toByte()
            var u = 1
            for (i in 8..15) {
                u += z[i].toInt() and 0xff
                z[i] = u.toByte()
                u = u ushr 8
            }
            b -= n; off += n
        }
        return c
    }

    /** XOR de m avec le flux XSalsa20 (nonce de 24 octets). */
    private fun xsalsa20Xor(m: ByteArray, n24: ByteArray, k: ByteArray): ByteArray {
        val sous = hsalsa20(n24.copyOfRange(0, 16), k)
        try { return salsa20Xor(m, n24.copyOfRange(16, 24), sous) }
        finally { sous.fill(0) }          // la sous-clé ne reste pas en mémoire
    }

    // ------------------------------------------------------------------ Poly1305

    private val MINUSP = intArrayOf(5, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 252)

    private fun add1305(h: IntArray, c: IntArray) {
        var u = 0
        for (j in 0..16) {
            u += h[j] + c[j]
            h[j] = u and 255
            u = u ushr 8
        }
    }

    private fun poly1305(m: ByteArray, mOff: Int, len: Int, k: ByteArray): ByteArray {
        val x = IntArray(17); val r = IntArray(17); val h = IntArray(17); val c = IntArray(17); val g = IntArray(17)
        for (j in 0..15) r[j] = k[j].toInt() and 0xff
        r[3] = r[3] and 15; r[4] = r[4] and 252; r[7] = r[7] and 15; r[8] = r[8] and 252
        r[11] = r[11] and 15; r[12] = r[12] and 252; r[15] = r[15] and 15
        var n = len
        var mo = mOff
        while (n > 0) {
            for (j in 0..16) c[j] = 0
            var j = 0
            while (j < 16 && j < n) { c[j] = m[mo + j].toInt() and 0xff; j++ }
            c[j] = 1
            mo += j; n -= j
            add1305(h, c)
            for (i in 0..16) {
                x[i] = 0
                for (jj in 0..16) x[i] += h[jj] * (if (jj <= i) r[i - jj] else 320 * r[i + 17 - jj])
            }
            for (i in 0..16) h[i] = x[i]
            var u = 0
            for (jj in 0..15) { u += h[jj]; h[jj] = u and 255; u = u ushr 8 }
            u += h[16]; h[16] = u and 3
            u = 5 * (u ushr 2)
            for (jj in 0..15) { u += h[jj]; h[jj] = u and 255; u = u ushr 8 }
            u += h[16]; h[16] = u
        }
        for (j in 0..16) g[j] = h[j]
        add1305(h, MINUSP)
        val s = -(h[16] ushr 7)
        for (j in 0..16) h[j] = h[j] xor (s and (g[j] xor h[j]))
        for (j in 0..15) c[j] = k[j + 16].toInt() and 0xff
        c[16] = 0
        add1305(h, c)
        return ByteArray(16) { h[it].toByte() }
    }

    // ------------------------------------------------------------------ secretbox (e1)

    /** Chiffre m. Résultat : authentificateur (16 octets) suivi du texte chiffré, comme l'attend Nuki. */
    fun secretbox(m: ByteArray, n24: ByteArray, k: ByteArray): ByteArray {
        val buf = ByteArray(32 + m.size)
        System.arraycopy(m, 0, buf, 32, m.size)
        val c = xsalsa20Xor(buf, n24, k)
        val mac = poly1305(c, 32, m.size, c.copyOfRange(0, 32))
        return mac + c.copyOfRange(32, c.size)
    }

    /** Déchiffre (authentificateur 16 octets + texte chiffré). Renvoie null si le message a été altéré. */
    fun secretboxOpen(box: ByteArray, n24: ByteArray, k: ByteArray): ByteArray? {
        if (box.size < 16) return null
        val mac = box.copyOfRange(0, 16)
        val chiffre = box.copyOfRange(16, box.size)
        val buf = ByteArray(32 + chiffre.size)
        System.arraycopy(chiffre, 0, buf, 32, chiffre.size)
        val x = xsalsa20Xor(buf, n24, k)            // x[0..32] = clé Poly1305, x[32..] = clair
        val attendu = poly1305(buf, 32, chiffre.size, x.copyOfRange(0, 32))
        var diff = 0
        for (i in 0..15) diff = diff or (mac[i].toInt() xor attendu[i].toInt())
        if (diff != 0) return null
        return x.copyOfRange(32, x.size)
    }

    // ------------------------------------------------------------------ Curve25519 (dh1)

    private val GF_121665 = longArrayOf(0xDB41, 1, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0)

    private fun car25519(o: LongArray) {
        for (i in 0..15) {
            o[i] += 1L shl 16
            val c = o[i] shr 16
            if (i < 15) o[i + 1] += c - 1 else o[0] += 38 * (c - 1)
            o[i] -= c shl 16
        }
    }

    private fun sel25519(p: LongArray, q: LongArray, b: Int) {
        val c = (b - 1).toLong().inv()
        for (i in 0..15) {
            val t = c and (p[i] xor q[i])
            p[i] = p[i] xor t
            q[i] = q[i] xor t
        }
    }

    private fun pack25519(n: LongArray): ByteArray {
        val m = LongArray(16)
        val t = n.copyOf()
        car25519(t); car25519(t); car25519(t)
        for (j in 0..1) {
            m[0] = t[0] - 0xffed
            for (i in 1..14) {
                m[i] = t[i] - 0xffff - ((m[i - 1] shr 16) and 1)
                m[i - 1] = m[i - 1] and 0xffff
            }
            m[15] = t[15] - 0x7fff - ((m[14] shr 16) and 1)
            val b = ((m[15] shr 16) and 1).toInt()
            m[14] = m[14] and 0xffff
            sel25519(t, m, 1 - b)
        }
        val o = ByteArray(32)
        for (i in 0..15) {
            o[2 * i] = (t[i] and 0xff).toByte()
            o[2 * i + 1] = (t[i] shr 8).toByte()
        }
        return o
    }

    private fun unpack25519(n: ByteArray): LongArray {
        val o = LongArray(16)
        for (i in 0..15) o[i] = (n[2 * i].toLong() and 0xff) + ((n[2 * i + 1].toLong() and 0xff) shl 8)
        o[15] = o[15] and 0x7fff
        return o
    }

    private fun add(o: LongArray, a: LongArray, b: LongArray) { for (i in 0..15) o[i] = a[i] + b[i] }
    private fun sub(o: LongArray, a: LongArray, b: LongArray) { for (i in 0..15) o[i] = a[i] - b[i] }

    private fun mul(o: LongArray, a: LongArray, b: LongArray) {
        val t = LongArray(31)
        for (i in 0..15) for (j in 0..15) t[i + j] += a[i] * b[j]
        for (i in 0..14) t[i] += 38 * t[i + 16]
        for (i in 0..15) o[i] = t[i]
        car25519(o); car25519(o)
    }

    private fun sq(o: LongArray, a: LongArray) = mul(o, a, a)

    private fun inv25519(i: LongArray): LongArray {
        val c = i.copyOf()
        for (a in 253 downTo 0) {
            sq(c, c)
            if (a != 2 && a != 4) mul(c, c, i)
        }
        return c
    }

    /** dh1 : crypto_scalarmult_curve25519(q, n, p). */
    fun scalarmult(n: ByteArray, p: ByteArray): ByteArray {
        val z = n.copyOf(32)
        z[31] = ((n[31].toInt() and 127) or 64).toByte()
        z[0] = (z[0].toInt() and 248).toByte()
        val x = unpack25519(p)
        val a = LongArray(16); val b = x.copyOf(); val c = LongArray(16); val d = LongArray(16)
        val e = LongArray(16); val f = LongArray(16)
        a[0] = 1; d[0] = 1
        for (i in 254 downTo 0) {
            val r = ((z[i shr 3].toInt() and 0xff) shr (i and 7)) and 1
            sel25519(a, b, r); sel25519(c, d, r)
            add(e, a, c); sub(a, a, c); add(c, b, d); sub(b, b, d)
            sq(d, e); sq(f, a); mul(a, c, a); mul(c, b, e)
            add(e, a, c); sub(a, a, c); sq(b, a); sub(c, d, f)
            mul(a, c, GF_121665); add(a, a, d); mul(c, c, a); mul(a, d, f)
            mul(d, b, x); sq(b, e)
            sel25519(a, b, r); sel25519(c, d, r)
        }
        val ci = inv25519(c)
        mul(a, a, ci)
        return pack25519(a)
    }

    /** Clé publique correspondant à une clé privée. */
    fun scalarmultBase(n: ByteArray): ByteArray = scalarmult(n, ByteArray(32).also { it[0] = 9 })
}
