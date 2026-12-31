package com.photobridge.engine.gpu.resource

internal class Bindings {
    private class Entry(
        val name: String,
        val handle: Int,
        val target: Int,
    )

    private val textures = ArrayList<Entry>()

    fun texture(
        name: String,
        texture: GlTexture,
    ): Bindings {
        require(textures.none { it.name == name }) { "Duplicate texture binding $name" }
        textures.add(Entry(name, texture.handle, texture.target))
        return this
    }

    fun rawTexture(
        name: String,
        handle: Int,
        target: Int = GlTexture.TARGET_2D,
    ): Bindings {
        require(textures.none { it.name == name }) { "Duplicate texture binding $name" }
        textures.add(Entry(name, handle, target))
        return this
    }

    internal fun names(): Array<String> = textures.map { it.name }.toTypedArray()
    internal fun handles(): IntArray = textures.map { it.handle }.toIntArray()
    internal fun targets(): IntArray = textures.map { it.target }.toIntArray()

}

internal class UniformBlock {
    private sealed interface Entry {
        val name: String
    }

    private class Scalar(
        override val name: String,
        val value: Int,
    ) : Entry

    private class Vector(
        override val name: String,
        val values: FloatArray,
        val matrix: Boolean = false,
    ) : Entry

    private class IntVector(
        override val name: String,
        val x: Int,
        val y: Int,
    ) : Entry

    private class Array1(
        override val name: String,
        val values: FloatArray,
        val components: Int,
    ) : Entry

    private val entries = ArrayList<Entry>()

    fun int(
        name: String,
        value: Int,
    ): UniformBlock {
        entries.add(Scalar(name, value))
        return this
    }

    fun ivec2(
        name: String,
        x: Int,
        y: Int,
    ): UniformBlock {
        entries.add(IntVector(name, x, y))
        return this
    }

    fun array1f(
        name: String,
        values: FloatArray,
    ): UniformBlock {
        require(values.isNotEmpty()) { "float array uniform $name must not be empty" }
        entries.add(Array1(name, values.copyOf(), 1))
        return this
    }

    fun array4f(
        name: String,
        values: FloatArray,
    ): UniformBlock {
        require(values.isNotEmpty() && values.size % 4 == 0) { "vec4 array uniform $name needs 4-aligned values" }
        entries.add(Array1(name, values.copyOf(), 4))
        return this
    }

    fun float(
        name: String,
        value: Float,
    ): UniformBlock = floats(name, floatArrayOf(value))

    fun vec2(
        name: String,
        x: Float,
        y: Float,
    ): UniformBlock = floats(name, floatArrayOf(x, y))

    fun vec3(
        name: String,
        x: Float,
        y: Float,
        z: Float,
    ): UniformBlock = floats(name, floatArrayOf(x, y, z))

    fun vec4(
        name: String,
        x: Float,
        y: Float,
        z: Float,
        w: Float,
    ): UniformBlock = floats(name, floatArrayOf(x, y, z, w))

    fun mat4(
        name: String,
        values: FloatArray,
    ): UniformBlock {
        require(values.size == 16) { "mat4 uniform $name needs 16 floats" }
        entries.add(Vector(name, values.copyOf(), matrix = true))
        return this
    }

    private fun floats(
        name: String,
        values: FloatArray,
    ): UniformBlock {
        require(values.size in 1..4) { "vecN uniform $name supports 1..4 floats" }
        entries.add(Vector(name, values.copyOf()))
        return this
    }

    internal fun packet(): NativeUniformPacket {
        val types = ArrayList<Int>()
        val counts = ArrayList<Int>()
        val integers = ArrayList<Int>()
        val floats = ArrayList<Float>()
        for (entry in entries) {
            when (entry) {
                is Scalar -> { types.add(0); counts.add(1); integers.add(entry.value) }
                is IntVector -> { types.add(1); counts.add(1); integers.add(entry.x); integers.add(entry.y) }
                is Array1 -> {
                    types.add(if (entry.components == 1) 7 else 8)
                    counts.add(entry.values.size / entry.components)
                    floats.addAll(entry.values.toList())
                }
                is Vector -> {
                    types.add(if (entry.matrix) 6 else entry.values.size + 1)
                    counts.add(1)
                    floats.addAll(entry.values.toList())
                }
            }
        }
        return NativeUniformPacket(entries.map { it.name }.toTypedArray(), types.toIntArray(), counts.toIntArray(), integers.toIntArray(), floats.toFloatArray())
    }
}

internal class NativeUniformPacket(
    val names: Array<String>,
    val types: IntArray,
    val counts: IntArray,
    val integers: IntArray,
    val floats: FloatArray,
)
