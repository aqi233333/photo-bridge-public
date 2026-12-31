package com.photobridge.engine.gpu.reference

import com.photobridge.engine.gpu.nativebridge.NativeGpu
import com.photobridge.core.model.ViewportSpec
import com.photobridge.core.plan.RenderPlan
import com.photobridge.core.plan.ViewportGeometry
import com.photobridge.engine.gpu.resource.Bindings
import com.photobridge.engine.gpu.resource.GlTexture
import com.photobridge.engine.gpu.resource.ProgramCache
import com.photobridge.engine.gpu.resource.TextureFormat
import com.photobridge.engine.gpu.resource.UniformBlock
import com.photobridge.engine.gpu.session.GpuSession

internal object LegacyViewportStage {
    fun needs(plan: RenderPlan): Boolean {
        val geometry = plan.geometry
        return plan.viewport != ViewportSpec() ||
            geometry.decodeWidth != geometry.width ||
            geometry.decodeHeight != geometry.height
    }

    fun apply(
        session: GpuSession,
        programs: ProgramCache,
        version: String,
        source: GlTexture,
        plan: RenderPlan,
    ): GlTexture {
        val geometry = plan.geometry
        val spec = plan.viewport
        val inverse = inverse(geometry, spec, source.width, source.height)

        NativeGpu.linearFilter(source.handle)

        val out = session.acquire(geometry.width, geometry.height, TextureFormat.RGBA8, "viewport")
        var keep = false
        try {
            session.pass(
                programs.get("viewport_apply", version),
                out,
                Bindings().texture("source", source),
                UniformBlock()
                    .vec4("uInvA", inverse[0], inverse[1], inverse[2], inverse[3])
                    .vec2("uInvT", inverse[4], inverse[5])
                    .vec2("uSrcSize", source.width.toFloat(), source.height.toFloat()),
            )
            keep = true
            return out
        } finally {
            if (!keep) session.release(out)
        }
    }

    private fun inverse(
        geometry: ViewportGeometry,
        spec: ViewportSpec,
        sourceWidth: Int,
        sourceHeight: Int,
    ): FloatArray {
        val crop = spec.pixelCrop(geometry.sourceWidth, geometry.sourceHeight)
        val rotatedW = spec.rotatedWidth(geometry.sourceWidth, geometry.sourceHeight).toDouble()
        val rotatedH = spec.rotatedHeight(geometry.sourceWidth, geometry.sourceHeight).toDouble()

        fun point(
            x: Double,
            y: Double,
        ): DoubleArray {
            var u: Double
            var v: Double
            when (spec.turns) {
                0 -> {
                    u = x
                    v = y
                }
                1 -> {
                    u = geometry.sourceHeight - y
                    v = x
                }
                2 -> {
                    u = geometry.sourceWidth - x
                    v = geometry.sourceHeight - y
                }
                else -> {
                    u = y
                    v = geometry.sourceWidth - x
                }
            }
            if (spec.flipH) u = rotatedW - u
            if (spec.flipV) v = rotatedH - v
            return doubleArrayOf(
                (u - crop.left) * geometry.width / crop.width,
                (v - crop.top) * geometry.height / crop.height,
            )
        }

        val p0 = point(0.0, 0.0)
        val pu = point(geometry.sourceWidth.toDouble(), 0.0)
        val pv = point(0.0, geometry.sourceHeight.toDouble())
        val a = (pu[0] - p0[0]) / sourceWidth
        val b = (pv[0] - p0[0]) / sourceHeight
        val c = (pu[1] - p0[1]) / sourceWidth
        val d = (pv[1] - p0[1]) / sourceHeight
        val det = a * d - b * c
        require(det != 0.0) { "Viewport affine is singular" }
        val ia = d / det
        val ib = -b / det
        val ic = -c / det
        val id = a / det
        return floatArrayOf(
            ia.toFloat(),
            ib.toFloat(),
            ic.toFloat(),
            id.toFloat(),
            (-(ia * p0[0] + ib * p0[1])).toFloat(),
            (-(ic * p0[0] + id * p0[1])).toFloat(),
        )
    }
}
