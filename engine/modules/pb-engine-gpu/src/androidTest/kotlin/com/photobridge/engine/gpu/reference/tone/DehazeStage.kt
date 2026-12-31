package com.photobridge.engine.gpu.reference.tone

import com.photobridge.engine.gpu.nativebridge.NativeGpu
import com.photobridge.engine.gpu.resource.Bindings
import com.photobridge.engine.gpu.resource.GlTexture
import com.photobridge.engine.gpu.resource.ProgramCache
import com.photobridge.engine.gpu.resource.TextureFormat
import com.photobridge.engine.gpu.resource.UniformBlock
import com.photobridge.engine.gpu.session.GpuSession
import kotlin.math.max
import kotlin.math.min

internal object DehazeStage {
    internal class Result(
        val plane: GlTexture,
        val plan: DehazePlan,
        val smallWidth: Int,
        val smallHeight: Int,
    )

    fun smallSize(
        width: Int,
        height: Int,
    ): Pair<Int, Int> = max(1, width / 4) to max(1, height / 4)

    fun prepare(
        session: GpuSession,
        programs: ProgramCache,
        version: String,
        source: GlTexture,
        amount: Double,
        floatSmall: Boolean,
        isCurrent: () -> Boolean,
    ): Result? {
        val (dw, dh) = smallSize(source.width, source.height)
        val smallFormat = if (floatSmall) TextureFormat.RGBA32F else TextureFormat.RGBA16F
        val small = session.acquire(dw, dh, smallFormat, "tone_dehaze_small")
        val tx = session.acquire(dw, dh, TextureFormat.R16F, "tone_dehaze_tx")
        val tmp = session.acquire(dw, dh, TextureFormat.R16F, "tone_dehaze_tmp")
        val plane = session.acquire(dw, dh, TextureFormat.R16F, "tone_dehaze_t")
        var keepPlane = false
        try {
            session.pass(
                programs.get("tone_dehaze_small", version),
                small,
                Bindings().texture("source", source),
                UniformBlock().ivec2("uSmallSize", dw, dh),
            )
            val packet = NativeGpu.planDehaze(small.framebuffer, dw, dh, amount / 100.0, isCurrent) ?: return null
            val plan = DehazePlan(packet[0], packet[1], packet[2], packet[3], packet[4], packet[5])

            session.pass(
                programs.get("tone_dehaze_tx", version),
                tx,
                Bindings().texture("uSmall", small),
                UniformBlock().vec3("uA", plan.aR, plan.aG, plan.aB).float("uOmega", plan.omega),
            )
            val radius = max(2, min(dw, dh) / 60)
            session.pass(
                programs.get("tone_dehaze_box", version),
                tmp,
                Bindings().texture("uT", tx),
                UniformBlock().int("uDir", 0).int("uRadius", radius).int("uClamp", 0),
            )
            session.pass(
                programs.get("tone_dehaze_box", version),
                plane,
                Bindings().texture("uT", tmp),
                UniformBlock().int("uDir", 1).int("uRadius", radius).int("uClamp", 1),
            )
            return Result(plane, plan, dw, dh).also { keepPlane = true }
        } finally {
            session.release(small)
            session.release(tx)
            session.release(tmp)
            if (!keepPlane) session.release(plane)
        }
    }
}
