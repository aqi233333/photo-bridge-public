package com.photobridge.engine.raw

import com.photobridge.core.model.dcp.DcpKernel

internal object DcpPacket {
    fun encode(state: DcpKernel.State): FloatArray {
        val hs = state.hsTab ?: floatArrayOf()
        val look = state.lkTab ?: floatArrayOf()
        val curve = state.curveLut ?: floatArrayOf()
        val header =
            floatArrayOf(1f, state.be) + state.pre + state.post + (state.hsMeta ?: FloatArray(4)) + (state.lkMeta ?: FloatArray(4)) +
                floatArrayOf(hs.size.toFloat(), look.size.toFloat(), curve.size.toFloat())
        check(header.size == 31)
        return header + hs + look + curve
    }
}
