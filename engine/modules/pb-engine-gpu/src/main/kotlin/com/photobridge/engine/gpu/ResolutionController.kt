package com.photobridge.engine.gpu

import com.photobridge.core.model.PipelineLimits
import java.io.Closeable
import java.util.concurrent.CopyOnWriteArrayList

enum class ResolutionSource { USER, PRESET, HOST_DEFAULT }

data class ResolutionSetting(val maxSide: Int, val source: ResolutionSource) {
    init {
        require(maxSide == 0 || maxSide in 1..PipelineLimits.MAX_DIMENSION) { "RESOLUTION_OUT_OF_RANGE" }
    }

    companion object {
        val HOST_DEFAULT = ResolutionSetting(2560, ResolutionSource.HOST_DEFAULT)
        val ORIGINAL = ResolutionSetting(0, ResolutionSource.USER)
    }
}

enum class ResolutionPreset(val maxSide: Int) {
    P1280(1280),
    P1920(1920),
    P2560(2560),
    P3840(3840),
    ORIGINAL(0);

    fun toSetting() = ResolutionSetting(maxSide, ResolutionSource.PRESET)
}

class ResolutionController(initial: ResolutionSetting = ResolutionSetting.HOST_DEFAULT) {
    @Volatile
    var setting: ResolutionSetting = initial
        private set

    private val listeners = CopyOnWriteArrayList<(ResolutionSetting) -> Unit>()

    fun set(value: ResolutionSetting) {
        setting = value
        notifyListeners()
    }

    fun setPreset(preset: ResolutionPreset) = set(preset.toSetting())

    fun setMaxSide(maxSide: Int, source: ResolutionSource = ResolutionSource.USER) =
        set(ResolutionSetting(maxSide, source))

    fun maxSide(): Int = setting.maxSide

    fun addListener(listener: (ResolutionSetting) -> Unit): Closeable {
        listeners.add(listener)
        return Closeable { listeners.remove(listener) }
    }

    private fun notifyListeners() {
        val current = setting
        listeners.forEach { it(current) }
    }
}
