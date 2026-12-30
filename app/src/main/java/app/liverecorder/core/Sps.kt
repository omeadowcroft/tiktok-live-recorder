package app.liverecorder.core

/** Reads the picture size from the codec setup data. */
object Sps {
    fun size(hevc: Boolean, config: ByteArray): Pair<Int, Int>? = try {
        val r = if (hevc) hevc(config) else avc(config)
        r.takeIf { it.first in 16..8192 && it.second in 16..8192 }
    } catch (_: IndexOutOfBoundsException) {
        null
    }

    private fun u16(b: ByteArray, i: Int) = ((b[i].toInt() and 0xff) shl 8) or (b[i + 1].toInt() and 0xff)

    private fun avc(c: ByteArray): Pair<Int, Int> {
        val n = u16(c, 6)
        val r = Bits(c.copyOfRange(9, 8 + n)) // skip the one byte NAL header
        val profile = r.bits(8); r.bits(16); r.ue()
        var chroma = 1
        if (profile in setOf(100, 110, 122, 244, 44, 83, 86, 118, 128, 138, 139, 134, 135)) {
            chroma = r.ue()
            if (chroma == 3) r.bits(1)
            r.ue(); r.ue(); r.bits(1)
            if (r.bits(1) == 1) for (i in 0 until if (chroma != 3) 8 else 12) if (r.bits(1) == 1) {
                var last = 8; var next = 8
                for (j in 0 until if (i < 6) 16 else 64) {
                    if (next != 0) next = (last + r.se() + 256) % 256
                    if (next != 0) last = next
                }
            }
        }
        r.ue()
        when (r.ue()) {
            0 -> r.ue()
            1 -> { r.bits(1); r.se(); r.se(); repeat(r.ue()) { r.se() } }
        }
        r.ue(); r.bits(1)
        val w = (r.ue() + 1) * 16
        val mapUnits = r.ue() + 1
        val frameOnly = r.bits(1)
        if (frameOnly == 0) r.bits(1)
        r.bits(1)
        val h = (2 - frameOnly) * mapUnits * 16
        if (r.bits(1) == 0) return w to h
        val subW = if (chroma == 1 || chroma == 2) 2 else 1
        val subH = (if (chroma == 1) 2 else 1) * (2 - frameOnly)
        val l = r.ue(); val rt = r.ue(); val t = r.ue(); val b = r.ue()
        return w - (l + rt) * subW to h - (t + b) * subH
    }

    private fun hevc(c: ByteArray): Pair<Int, Int> {
        var i = 23
        repeat(c[22].toInt() and 0xff) {
            val type = c[i].toInt() and 0x3f
            val count = u16(c, i + 1); i += 3
            repeat(count) {
                val n = u16(c, i); i += 2
                if (type == 33) return hevcSps(c.copyOfRange(i + 2, i + n))
                i += n
            }
        }
        throw IndexOutOfBoundsException()
    }

    private fun hevcSps(b: ByteArray): Pair<Int, Int> {
        val r = Bits(b)
        r.bits(4)
        val sub = r.bits(3); r.bits(1)
        r.skip(88 + 8)
        val profile = BooleanArray(sub); val level = BooleanArray(sub)
        for (k in 0 until sub) { profile[k] = r.bits(1) == 1; level[k] = r.bits(1) == 1 }
        if (sub > 0) r.skip((8 - sub) * 2)
        for (k in 0 until sub) { if (profile[k]) r.skip(88); if (level[k]) r.skip(8) }
        r.ue()
        val chroma = r.ue()
        if (chroma == 3) r.bits(1)
        val w = r.ue(); val h = r.ue()
        if (r.bits(1) == 0) return w to h
        val subW = if (chroma == 1 || chroma == 2) 2 else 1
        val subH = if (chroma == 1) 2 else 1
        val l = r.ue(); val rt = r.ue(); val t = r.ue(); val bt = r.ue()
        return w - (l + rt) * subW to h - (t + bt) * subH
    }

    private class Bits(raw: ByteArray) {
        private val d: ByteArray
        private var p = 0

        init { // drop the 03 bytes that stop start codes appearing inside the data
            val out = java.io.ByteArrayOutputStream(raw.size)
            var zeros = 0
            for (b in raw) {
                if (zeros >= 2 && b.toInt() == 3) { zeros = 0; continue }
                zeros = if (b.toInt() == 0) zeros + 1 else 0
                out.write(b.toInt())
            }
            d = out.toByteArray()
        }

        fun skip(n: Int) { p += n }
        fun bits(n: Int): Int {
            var v = 0
            repeat(n) { v = (v shl 1) or ((d[p shr 3].toInt() shr (7 - (p and 7))) and 1); p++ }
            return v
        }
        fun ue(): Int {
            var z = 0
            while (bits(1) == 0) if (++z > 31) throw IndexOutOfBoundsException()
            return (1 shl z) - 1 + bits(z)
        }
        fun se(): Int { val v = ue(); return if (v and 1 == 1) (v + 1) / 2 else -(v / 2) }
    }
}
