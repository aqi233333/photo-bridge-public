package com.photobridge.engine.color

import android.graphics.Bitmap
import com.photobridge.core.model.ColorMatchSegmentation
import com.photobridge.core.model.FaceMesh
import java.util.concurrent.CancellationException
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

internal class PortraitSkinMask(
    private val current: () -> Boolean,
) {
    data class Mask(
        val weights: FloatArray,
        val width: Int,
        val height: Int,
    )

    private fun checkpoint() {
        if (!current() || Thread.currentThread().isInterrupted) throw CancellationException()
    }

    fun build(
        bitmap: Bitmap,
        face: FaceMesh,
        segmentation: ColorMatchSegmentation,
    ): Mask {
        checkpoint()
        val scale = minOf(1.0, 2048.0 / maxOf(bitmap.width, bitmap.height))
        val ww = maxOf(32, (bitmap.width * scale).roundToInt())
        val wh = maxOf(32, (bitmap.height * scale).roundToInt())
        val work = if (ww == bitmap.width && wh == bitmap.height) bitmap else Bitmap.createScaledBitmap(bitmap, ww, wh, true)
        try {
            val xyz = face.copyCoordinates()
            val lm = FloatArray(956) { i -> xyz[(i / 2) * 3 + i % 2] }
            val raw = segmentation.copyClasses()
            val skin = FloatArray(ww * wh)
            val faceSkin = BooleanArray(ww * wh)
            for (y in 0 until wh) {
                checkpoint()
                for (x in 0 until ww) {
                    val cy = minOf(segmentation.height - 1, ((y + .5) * segmentation.height / wh).toInt())
                    val cx = minOf(segmentation.width - 1, ((x + .5) * segmentation.width / ww).toInt())
                    val category = raw[cy * segmentation.width + cx].toInt()
                    skin[y * ww + x] = if (category == 2 || category == 3) 1f else 0f
                    faceSkin[y * ww + x] = category == 3
                }
            }
            val weight = buildWeight(lm, faceSkin, ww, wh)
            val gate = BooleanArray(skin.size) { weight[it] > 0.02f }
            for (i in skin.indices) if (!gate[i]) skin[i] = 0f
            val g = geometry(lm, ww, wh)
            checkpoint()
            growToEdges(skin, work, gate, g.grow, ww, wh)
            checkpoint()
            morphClose(skin, g.r, ww, wh)
            checkpoint()
            fillSmallEnclosedHoles(skin, g.holeMax, ww, wh)
            checkpoint()
            expandAndRamp(skin, max(2, g.r * 2), ww, wh)
            for (i in skin.indices) {
                val value = skin[i] * weight[i]
                check(value.isFinite()) { "SKIN_MASK_NONFINITE" }
                skin[i] = value.coerceIn(0f, 1f)
            }
            checkpoint()
            return Mask(skin, ww, wh)
        } finally {
            if (work !== bitmap) work.recycle()
        }
    }

    private val faceOval =
        intArrayOf(
            10,
            338,
            297,
            332,
            284,
            251,
            389,
            356,
            454,
            323,
            361,
            288,
            397,
            365,
            379,
            378,
            400,
            377,
            152,
            148,
            176,
            149,
            150,
            136,
            172,
            58,
            132,
            93,
            234,
            127,
            162,
            21,
            54,
            103,
            67,
            109,
        )

    private val chin = 152

    private fun buildWeight(
        lm: FloatArray?,
        faceSkin: BooleanArray,
        w: Int,
        h: Int,
    ): FloatArray {
        val out = FloatArray(w * h)
        if (lm == null || lm.size < 478 * 2) {
            out.fill(1f)
            return out
        }
        var minX = 1f
        var minY = 1f
        var maxX = 0f
        var maxY = 0f
        val fx = FloatArray(faceOval.size)
        val fy = FloatArray(faceOval.size)
        faceOval.forEachIndexed { i, idx ->
            val x = lm[idx * 2]
            val y = lm[idx * 2 + 1]
            fx[i] = x
            fy[i] = y
            if (x < minX) minX = x
            if (y < minY) minY = y
            if (x > maxX) maxX = x
            if (y > maxY) maxY = y
        }
        val faceW = (maxX - minX).coerceAtLeast(0.02f)
        val faceH = (maxY - minY).coerceAtLeast(0.02f)
        val chinX = lm[chin * 2]
        val chinY = lm[chin * 2 + 1]

        val xs = FloatArray(fx.size)
        for (y in 0 until h) {
            checkpoint()
            val py = (y + 0.5f) / h
            var cnt = 0
            var j = fx.size - 1
            for (i in fx.indices) {
                if ((fy[i] > py) != (fy[j] > py)) {
                    xs[cnt++] = fx[i] + (py - fy[i]) * (fx[j] - fx[i]) / (fy[j] - fy[i] + 1e-9f)
                }
                j = i
            }
            if (cnt >= 2) {
                java.util.Arrays.sort(xs, 0, cnt)
                var k = 0
                while (k + 1 < cnt) {
                    val x0 = (xs[k] * w - 0.5f).roundToInt().coerceIn(0, w - 1)
                    val x1 = (xs[k + 1] * w - 0.5f).roundToInt().coerceIn(0, w - 1)
                    for (x in x0..x1) out[y * w + x] = 1f
                    k += 2
                }
            }
        }

        val neckHalfW = faceW * 0.95f
        for (y in 0 until h) {
            checkpoint()
            val py = (y + 0.5f) / h
            val t = (py - chinY) / faceH
            if (t !in -0.15f..1.15f) continue
            val v = (1f - smoothstep(0.55f, 1.15f, t)) * smoothstep(-0.15f, 0f, t)
            if (v <= 0.001f) continue
            for (x in 0 until w) {
                if (x == 0) checkpoint()
                val px = (x + 0.5f) / w
                val hw = 1f - smoothstep(0.65f, 1.10f, kotlin.math.abs(px - chinX) / neckHalfW)
                val nv = v * hw
                val i = y * w + x
                if (nv > out[i]) out[i] = nv
            }
        }
        val ex0 = ((minX - faceW * 0.08f) * w).toInt().coerceIn(0, w - 1)
        val ex1 = ((maxX + faceW * 0.08f) * w).toInt().coerceIn(0, w - 1)
        val ey0 = ((minY - faceH * 0.30f) * h).toInt().coerceIn(0, h - 1)
        val ey1 = ((maxY + faceH * 0.03f) * h).toInt().coerceIn(0, h - 1)
        for (y in ey0..ey1) {
            checkpoint()
            val row = y * w
            for (x in ex0..ex1) if (faceSkin[row + x]) out[row + x] = 1f
        }

        val soft = FloatArray(out.size)
        boxBlur(out, soft, max(1, (faceW * w * .02f).roundToInt()), w, h)
        return soft
    }

    private fun smoothstep(
        e0: Float,
        e1: Float,
        x: Float,
    ): Float {
        val t = ((x - e0) / (e1 - e0)).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }

    private fun growToEdges(
        mask: FloatArray,
        bmp: Bitmap,
        gate: BooleanArray,
        maxDepth: Int,
        w: Int,
        h: Int,
    ) {
        val px = IntArray(w * h)
        bmp.getPixels(px, 0, w, 0, 0, w, h)
        val lum = FloatArray(w * h)
        for (i in px.indices) {
            val c = px[i]
            lum[i] = (
                0.299f * ((c shr 16) and 0xFF) +
                    0.587f * ((c shr 8) and 0xFF) +
                    0.114f * (c and 0xFF)
            ) / 255f
        }
        val rawEdge = BooleanArray(w * h)
        val t2 = 0.18f * 0.18f
        for (y in 1 until h - 1) {
            for (x in 1 until w - 1) {
                val i = y * w + x
                val gx = lum[i + 1] - lum[i - 1]
                val gy = lum[i + w] - lum[i - w]
                if (gx * gx + gy * gy > t2) rawEdge[i] = true
            }
        }
        val edge = BooleanArray(w * h)
        for (y in 0 until h) {
            for (x in 0 until w) {
                if (x == 0) checkpoint()
                if (!rawEdge[y * w + x]) continue
                for (dy in -1..1) {
                    for (dx in -1..1) {
                        val yy = y + dy
                        val xx = x + dx
                        if (yy in 0 until h && xx in 0 until w) edge[yy * w + xx] = true
                    }
                }
            }
        }

        val visited = BooleanArray(w * h)
        val dist = IntArray(w * h)
        val q = IntArray(w * h)
        var head = 0
        var tail = 0
        for (i in mask.indices) {
            if (mask[i] > 0.5f && gate[i]) {
                visited[i] = true
                dist[i] = 0
                q[tail++] = i
            }
        }
        while (head < tail) {
            if ((head and 4095) == 0) checkpoint()
            val i = q[head++]
            val d = dist[i]
            if (d >= maxDepth) continue
            val x = i % w
            val y = i / w
            if (x > 0) {
                val j = i - 1
                if (!visited[j] && gate[j] && !edge[j]) {
                    visited[j] = true
                    dist[j] = d + 1
                    q[tail++] = j
                }
            }
            if (x < w - 1) {
                val j = i + 1
                if (!visited[j] && gate[j] && !edge[j]) {
                    visited[j] = true
                    dist[j] = d + 1
                    q[tail++] = j
                }
            }
            if (y > 0) {
                val j = i - w
                if (!visited[j] && gate[j] && !edge[j]) {
                    visited[j] = true
                    dist[j] = d + 1
                    q[tail++] = j
                }
            }
            if (y < h - 1) {
                val j = i + w
                if (!visited[j] && gate[j] && !edge[j]) {
                    visited[j] = true
                    dist[j] = d + 1
                    q[tail++] = j
                }
            }
        }
        for (i in mask.indices) mask[i] = if (visited[i]) 1f else 0f
    }

    private class Geom(
        val r: Int,
        val holeMax: Int,
        val grow: Int,
    )

    private fun geometry(
        lm: FloatArray?,
        w: Int,
        h: Int,
    ): Geom {
        if (lm == null || lm.size < 478 * 2) return Geom(4, 40, 8)
        var minX = 1f
        var minY = 1f
        var maxX = 0f
        var maxY = 0f
        for (idx in faceOval) {
            val x = lm[idx * 2]
            val y = lm[idx * 2 + 1]
            if (x < minX) minX = x
            if (y < minY) minY = y
            if (x > maxX) maxX = x
            if (y > maxY) maxY = y
        }
        val fw = (maxX - minX).coerceAtLeast(0.02f) * w
        val fh = (maxY - minY).coerceAtLeast(0.02f) * h
        val r = (fw * 0.03f).roundToInt().coerceIn(4, 24)
        val holeMax = (fw * fh * 0.0025f).roundToInt().coerceIn(40, 3000)
        val grow = (fw * 0.10f).roundToInt().coerceIn(8, 80)
        return Geom(r, holeMax, grow)
    }

    private fun morphClose(
        m: FloatArray,
        r: Int,
        w: Int,
        h: Int,
    ) {
        if (r <= 0) return
        val a = FloatArray(m.size)
        val b = FloatArray(m.size)
        morphH(m, a, w, h, r, true)
        morphV(a, b, w, h, r, true)
        morphH(b, a, w, h, r, false)
        morphV(a, m, w, h, r, false)
    }

    private fun morphH(
        src: FloatArray,
        dst: FloatArray,
        w: Int,
        h: Int,
        r: Int,
        dilate: Boolean,
    ) {
        val dq = IntArray(w)
        for (y in 0 until h) {
            checkpoint()
            val row = y * w
            var head = 0
            var tail = 0
            for (i in 0 until min(r + 1, w)) {
                while (tail > head && better(src[row + i], src[row + dq[tail - 1]], dilate)) tail--
                dq[tail++] = i
            }
            for (x in 0 until w) {
                if (x == 0) checkpoint()
                while (head < tail && dq[head] < x - r) head++
                dst[row + x] = src[row + dq[head]]
                val add = x + r + 1
                if (add < w) {
                    while (tail > head && better(src[row + add], src[row + dq[tail - 1]], dilate)) tail--
                    dq[tail++] = add
                }
            }
        }
    }

    private fun morphV(
        src: FloatArray,
        dst: FloatArray,
        w: Int,
        h: Int,
        r: Int,
        dilate: Boolean,
    ) {
        val dq = IntArray(h)
        for (x in 0 until w) {
            if (x == 0) checkpoint()
            var head = 0
            var tail = 0
            for (i in 0 until min(r + 1, h)) {
                while (tail > head && better(src[i * w + x], src[dq[tail - 1] * w + x], dilate)) tail--
                dq[tail++] = i
            }
            for (y in 0 until h) {
                checkpoint()
                while (head < tail && dq[head] < y - r) head++
                dst[y * w + x] = src[dq[head] * w + x]
                val add = y + r + 1
                if (add < h) {
                    while (tail > head && better(src[add * w + x], src[dq[tail - 1] * w + x], dilate)) tail--
                    dq[tail++] = add
                }
            }
        }
    }

    private fun better(
        a: Float,
        b: Float,
        dilate: Boolean,
    ): Boolean = if (dilate) a >= b else a <= b

    private fun fillSmallEnclosedHoles(
        m: FloatArray,
        maxArea: Int,
        w: Int,
        h: Int,
    ) {
        val n = w * h
        val outside = BooleanArray(n)
        val q = IntArray(n)
        var head = 0
        var tail = 0

        fun seed(i: Int) {
            if (!outside[i] && m[i] < 0.5f) {
                outside[i] = true
                q[tail++] = i
            }
        }
        for (x in 0 until w) {
            if (x == 0) checkpoint()
            seed(x)
            seed((h - 1) * w + x)
        }
        for (y in 0 until h) {
            checkpoint()
            seed(y * w)
            seed(y * w + w - 1)
        }
        while (head < tail) {
            if ((head and 4095) == 0) checkpoint()
            val i = q[head++]
            val x = i % w
            val y = i / w
            if (x > 0) seed(i - 1)
            if (x < w - 1) seed(i + 1)
            if (y > 0) seed(i - w)
            if (y < h - 1) seed(i + w)
        }
        val visited = BooleanArray(n)
        val comp = IntArray(n)
        for (start in 0 until n) {
            if ((start and 4095) == 0) checkpoint()
            if (m[start] >= 0.5f || outside[start] || visited[start]) continue
            var hh = 0
            var tt = 0
            comp[tt++] = start
            visited[start] = true
            while (hh < tt) {
                val i = comp[hh++]
                val x = i % w
                val y = i / w
                if (x > 0) {
                    val j = i - 1
                    if (!visited[j] && !outside[j] && m[j] < 0.5f) {
                        visited[j] = true
                        comp[tt++] = j
                    }
                }
                if (x < w - 1) {
                    val j = i + 1
                    if (!visited[j] && !outside[j] && m[j] < 0.5f) {
                        visited[j] = true
                        comp[tt++] = j
                    }
                }
                if (y > 0) {
                    val j = i - w
                    if (!visited[j] && !outside[j] && m[j] < 0.5f) {
                        visited[j] = true
                        comp[tt++] = j
                    }
                }
                if (y < h - 1) {
                    val j = i + w
                    if (!visited[j] && !outside[j] && m[j] < 0.5f) {
                        visited[j] = true
                        comp[tt++] = j
                    }
                }
            }
            if (tt in 1..maxArea) for (k in 0 until tt) m[comp[k]] = 1f
        }
    }

    private fun expandAndRamp(
        m: FloatArray,
        expand: Int,
        w: Int,
        h: Int,
    ) {
        if (expand <= 0) return
        val n = w * h
        val inner = BooleanArray(n) { m[it] >= 0.5f }
        val exterior = BooleanArray(n)
        val q = IntArray(n)
        var head = 0
        var tail = 0

        fun seedExterior(i: Int) {
            if (!exterior[i] && !inner[i]) {
                exterior[i] = true
                q[tail++] = i
            }
        }
        for (x in 0 until w) {
            if (x == 0) checkpoint()
            seedExterior(x)
            seedExterior((h - 1) * w + x)
        }
        for (y in 0 until h) {
            checkpoint()
            seedExterior(y * w)
            seedExterior(y * w + w - 1)
        }
        while (head < tail) {
            if ((head and 4095) == 0) checkpoint()
            val i = q[head++]
            val x = i % w
            val y = i / w
            if (x > 0) seedExterior(i - 1)
            if (x < w - 1) seedExterior(i + 1)
            if (y > 0) seedExterior(i - w)
            if (y < h - 1) seedExterior(i + w)
        }
        val inf = 1e9f
        val dist = FloatArray(n) { if (inner[it]) 0f else inf }
        val dg = 1.4142135f
        for (y in 0 until h) {
            checkpoint()
            for (x in 0 until w) {
                if (x == 0) checkpoint()
                val i = y * w + x
                if (dist[i] == 0f) continue
                var d = dist[i]
                if (x > 0) d = min(d, dist[i - 1] + 1f)
                if (y > 0) {
                    d = min(d, dist[i - w] + 1f)
                    if (x > 0) d = min(d, dist[i - w - 1] + dg)
                    if (x < w - 1) d = min(d, dist[i - w + 1] + dg)
                }
                dist[i] = d
            }
        }
        for (y in h - 1 downTo 0) {
            for (x in w - 1 downTo 0) {
                val i = y * w + x
                if (dist[i] == 0f) continue
                var d = dist[i]
                if (x < w - 1) d = min(d, dist[i + 1] + 1f)
                if (y < h - 1) {
                    d = min(d, dist[i + w] + 1f)
                    if (x < w - 1) d = min(d, dist[i + w + 1] + dg)
                    if (x > 0) d = min(d, dist[i + w - 1] + dg)
                }
                dist[i] = d
            }
        }
        for (i in 0 until n) {
            if (inner[i]) {
                m[i] = 1f
            } else if (!exterior[i]) {
                m[i] = 0f
            } else {
                val t = 1f - dist[i] / expand
                m[i] = if (t <= 0f) 0f else t * t * (3f - 2f * t)
            }
        }
    }

    private fun boxBlur(
        src: FloatArray,
        dst: FloatArray,
        r: Int,
        w: Int,
        h: Int,
    ) {
        val tmp = FloatArray(src.size)
        for (y in 0 until h) {
            checkpoint()
            var sum = 0f
            var cnt = 0
            for (i in 0..min(r, w - 1)) {
                sum += src[y * w + i]
                cnt++
            }
            for (x in 0 until w) {
                if (x == 0) checkpoint()
                dst[y * w + x] = sum / cnt
                val add = x + r + 1
                if (add < w) {
                    sum += src[y * w + add]
                    cnt++
                }
                val sub = x - r
                if (sub >= 0) {
                    sum -= src[y * w + sub]
                    cnt--
                }
            }
        }
        for (x in 0 until w) {
            if (x == 0) checkpoint()
            var sum = 0f
            var cnt = 0
            for (i in 0..min(r, h - 1)) {
                sum += dst[i * w + x]
                cnt++
            }
            for (y in 0 until h) {
                checkpoint()
                tmp[y * w + x] = sum / cnt
                val add = y + r + 1
                if (add < h) {
                    sum += dst[add * w + x]
                    cnt++
                }
                val sub = y - r
                if (sub >= 0) {
                    sum -= dst[sub * w + x]
                    cnt--
                }
            }
        }
        System.arraycopy(tmp, 0, dst, 0, dst.size)
    }

}
