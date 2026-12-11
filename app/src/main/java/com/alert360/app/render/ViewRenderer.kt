package com.alert360.app.render

import com.alert360.app.source.YuvPicture
import com.alert360.core.geometry.PerspectiveView
import com.alert360.core.geometry.RemapTable
import com.alert360.core.geometry.SourceProjection

/**
 * Turns source pictures (fisheye, panorama, or plain) into a set of upright
 * perspective views by gathering pixels through precomputed lookup tables.
 * Each view is an ARGB IntArray ready for Bitmap.setPixels.
 *
 * For two-plane sources (one lens per video track) call [renderPlane] once
 * per plane; each call fills only the view pixels that come from that plane.
 */
class ViewRenderer(projection: SourceProjection, val views: List<PerspectiveView>) {
    private val tables: List<RemapTable> = views.map { RemapTable.build(it, projection) }

    /** Cached byte offsets into Y and UV planes for the last seen stride layout. */
    private class Offsets(val key: List<Int>, val y: Array<IntArray>, val uv: Array<IntArray>)
    private var cached: Offsets? = null

    fun newOutputs(): Array<IntArray> = Array(views.size) { IntArray(views[it].width * views[it].height) }

    private fun offsetsFor(p: YuvPicture): Offsets {
        val key = listOf(p.crop.left, p.crop.top, p.yRowStride, p.yPixelStride, p.uvRowStride, p.uvPixelStride, p.width, p.height)
        cached?.let { if (it.key == key) return it }
        val ys = Array(tables.size) { t ->
            val tb = tables[t]
            IntArray(tb.size) { i ->
                val x = (tb.xs[i] + p.crop.left).coerceAtMost(p.crop.left + p.width - 1)
                val y = (tb.ys[i] + p.crop.top).coerceAtMost(p.crop.top + p.height - 1)
                y * p.yRowStride + x * p.yPixelStride
            }
        }
        val uvs = Array(tables.size) { t ->
            val tb = tables[t]
            IntArray(tb.size) { i ->
                val x = ((tb.xs[i] + p.crop.left).coerceAtMost(p.crop.left + p.width - 1)) shr 1
                val y = ((tb.ys[i] + p.crop.top).coerceAtMost(p.crop.top + p.height - 1)) shr 1
                y * p.uvRowStride + x * p.uvPixelStride
            }
        }
        return Offsets(key, ys, uvs).also { cached = it }
    }

    fun renderPlane(pic: YuvPicture, plane: Int, out: Array<IntArray>) {
        val off = offsetsFor(pic)
        val yb = pic.y; val ub = pic.u; val vb = pic.v
        val yLimit = yb.limit(); val uLimit = ub.limit(); val vLimit = vb.limit()
        for (t in tables.indices) {
            val tb = tables[t]
            val dst = out[t]
            val yo = off.y[t]; val uvo = off.uv[t]
            val planes = tb.planes
            for (i in 0 until tb.size) {
                val pl = planes[i].toInt()
                if (pl != plane) {
                    if (pl < 0) dst[i] = 0xff000000.toInt()
                    continue
                }
                val yi = yo[i]; val ci = uvo[i]
                if (yi >= yLimit || ci >= uLimit || ci >= vLimit) continue
                val yy = (yb.get(yi).toInt() and 0xff) - 16
                val u = (ub.get(ci).toInt() and 0xff) - 128
                val v = (vb.get(ci).toInt() and 0xff) - 128
                // BT.601 limited range -> RGB, integer approximation.
                val c = 298 * yy
                var r = (c + 409 * v + 128) shr 8
                var g = (c - 100 * u - 208 * v + 128) shr 8
                var b = (c + 516 * u + 128) shr 8
                r = if (r < 0) 0 else if (r > 255) 255 else r
                g = if (g < 0) 0 else if (g > 255) 255 else g
                b = if (b < 0) 0 else if (b > 255) 255 else b
                dst[i] = (0xff shl 24) or (r shl 16) or (g shl 8) or b
            }
        }
    }
}
