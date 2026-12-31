package com.photobridge.engine.gpu.reference.tone

import com.photobridge.core.model.ToneParameters
import com.photobridge.core.model.ToneParameters.NativeLayout
import com.photobridge.engine.gpu.resource.GlTexture
import com.photobridge.engine.gpu.resource.ProgramCache
import com.photobridge.engine.gpu.session.GpuSession

internal class LegacyToneChain(
    private val programs: ProgramCache,
    private val version: String,
    private val floatSmall: Boolean,
) {
    fun render(
        session: GpuSession,
        source: GlTexture,
        tone: ToneParameters,
        isCurrent: () -> Boolean,
    ): GlTexture {
        val values = tone.toNative()
        val temporaries = ArrayList<GlTexture>()
        var result: GlTexture? = null
        try {
            var current = source
            if (values[NativeLayout.DENOISE] > 0.01) {
                current = DenoiseStage.apply(session, programs, version, current, values[NativeLayout.DENOISE])
                temporaries.add(current)
            }

            val dehaze =
                if (values[NativeLayout.DEHAZE] > 0.01) {
                    DehazeStage.prepare(
                        session,
                        programs,
                        version,
                        current,
                        values[NativeLayout.DEHAZE],
                        floatSmall,
                        isCurrent,
                    )?.also { it -> temporaries.add(it.plane) }
                } else {
                    null
                }

            val toneOut = ToneStage.apply(session, programs, version, current, tone, dehaze)
            temporaries.add(toneOut)
            current = toneOut

            var gain: GlTexture? = null
            var lift: GlTexture? = null
            if (LocalToneStage.hasLocal(values) || values[NativeLayout.LIGHT_LIFT] > 0.01) {
                val luma = LocalToneStage.lumaQuarter(session, programs, version, current)
                temporaries.add(luma)
                if (LocalToneStage.hasLocal(values)) {
                    gain =
                        LocalToneStage.localGain(
                            session,
                            programs,
                            version,
                            luma,
                            values[NativeLayout.SHADOWS],
                            values[NativeLayout.HIGHLIGHTS],
                            values[NativeLayout.CLARITY],
                        ).also { temporaries.add(it) }
                }
                if (values[NativeLayout.LIGHT_LIFT] > 0.01) {
                    lift = LocalToneStage.liftGain(session, programs, version, luma, values[NativeLayout.LIGHT_LIFT])
                    temporaries.add(lift)
                }
            }

            val colored = ColorStage.apply(session, programs, version, current, tone, gain, lift)
            result = colored
            temporaries.add(colored)
            return colored
        } finally {
            temporaries.forEach { if (it !== result) session.release(it) }
        }
    }
}
