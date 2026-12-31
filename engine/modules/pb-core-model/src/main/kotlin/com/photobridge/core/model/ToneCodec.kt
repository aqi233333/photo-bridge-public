package com.photobridge.core.model

import java.util.Collections
import kotlin.math.max
import kotlin.math.min

data class ToneSpec(
    val key: String,
    val label: String,
    val default: Double,
    val min: Double,
    val max: Double,
    val scratchGroup: String? = null,
    val scratchBytesPerPixel: Int = 0,
    val scratchSigned: Boolean = false,
)

class ToneParameters internal constructor(
    values: List<Double>,
    curvePoints: List<ToneCurvePoint> = ToneCurve.IDENTITY,
    channelCurvePoints: List<List<ToneCurvePoint>> = List(3) { ToneCurve.IDENTITY },
) {
    object NativeLayout {
        const val EXPOSURE = 0
        const val TEMPERATURE = 1
        const val TINT = 2
        const val BLACK_POINT = 3
        const val WHITE_POINT = 4
        const val GAMMA = 5
        const val CONTRAST = 6
        const val SATURATION = 7
        const val VIBRANCE = 8
        const val SHARPEN = 9
        const val MONOCHROME = 10
        const val HIGHLIGHTS = 11
        const val SHADOWS = 12
        const val FADE = 13
        const val DEHAZE = 14
        const val CLARITY = 15
        const val VIGNETTE = 16
        const val DENOISE = 17
        const val LIGHT_LIFT = 18
        const val COUNT = 19
        const val HSL_START = COUNT
        const val HSL_COUNT = 24
        const val CURVE_START = COUNT + HSL_COUNT
        const val CURVE_COUNT = ToneCurve.LUT_SIZE
        const val CHANNEL_CURVE_START = CURVE_START + CURVE_COUNT
        const val CHANNEL_CURVE_COUNT = ToneCurve.LUT_SIZE
        const val CHANNEL_COUNT = 3
        const val TOTAL = CHANNEL_CURVE_START + CHANNEL_CURVE_COUNT * CHANNEL_COUNT
    }

    private val values = values.toList()
    val curve: List<ToneCurvePoint> = ToneCurve.validate(curvePoints.toList())
    val channelCurves: List<List<ToneCurvePoint>> = channelCurvePoints.map { ToneCurve.validate(it.toList()) }

    init {
        require(values.size == NativeLayout.COUNT + NativeLayout.HSL_COUNT)
        require(channelCurves.size == NativeLayout.CHANNEL_COUNT)
    }

    fun value(key: String): Double = values[ToneCodec.specs.indexOfFirst { it.key == key }.also { require(it >= 0) }]

    fun channelCurve(channel: Int): List<ToneCurvePoint> = channelCurves[channel]

    fun toNative(): DoubleArray {
        val result = DoubleArray(NativeLayout.TOTAL)
        values.forEachIndexed { index, value -> result[index] = value }
        val lut = ToneCurve.lut(curve, NativeLayout.CURVE_COUNT)
        lut.copyInto(result, NativeLayout.CURVE_START)
        channelCurves.forEachIndexed { channel, points ->
            val channelLut = ToneCurve.lut(points, NativeLayout.CHANNEL_CURVE_COUNT)
            channelLut.copyInto(result, NativeLayout.CHANNEL_CURVE_START + channel * NativeLayout.CHANNEL_CURVE_COUNT)
        }
        return result
    }

    fun scratchBytesPerPixel(): Int =
        ToneCodec.specs
            .withIndex()
            .filter { (index, spec) ->
                spec.scratchGroup != null && (if (spec.scratchSigned) values[index] != 0.0 else values[index] > 0.0)
            }.groupBy { it.value.scratchGroup }
            .values
            .sumOf { group -> group.maxOf { it.value.scratchBytesPerPixel } }
}

object ToneCodec {
    const val TYPE = "photobridge.legacy.global.v1"
    const val INSTANCE = "global.tone"
    const val CURVE_KEY = "curve"
    val CHANNEL_CURVE_KEYS = listOf("curveR", "curveG", "curveB")
    private val CURVE_KEYS = listOf(CURVE_KEY) + CHANNEL_CURVE_KEYS
    val specs: List<ToneSpec> =
        Collections.unmodifiableList(
            listOf(
                ToneSpec("exposure", "曝光", 0.0, -5.0, 5.0),
                ToneSpec("temperature", "色温偏移", 0.0, -100.0, 100.0),
                ToneSpec("tint", "色调", 0.0, -100.0, 100.0),
                ToneSpec("blackPoint", "黑场", 0.0, 0.0, 0.49),
                ToneSpec("whitePoint", "白场", 1.0, 0.51, 1.0),
                ToneSpec("gamma", "中间调", 1.0, 0.5, 2.0),
                ToneSpec("contrast", "对比度", 0.0, -100.0, 100.0),
                ToneSpec("saturation", "饱和度", 1.0, 0.0, 2.0),
                ToneSpec("vibrance", "自然饱和度", 0.0, 0.0, 100.0),
                ToneSpec("sharpen", "锐化", 0.0, 0.0, 200.0, scratchGroup = "sharpen", scratchBytesPerPixel = 12),
                ToneSpec("monochrome", "黑白", 0.0, 0.0, 1.0),
                ToneSpec("highlights", "高光", 0.0, -100.0, 100.0, scratchGroup = "lift", scratchBytesPerPixel = 8, scratchSigned = true),
                ToneSpec("shadows", "阴影", 0.0, -100.0, 100.0, scratchGroup = "lift", scratchBytesPerPixel = 8, scratchSigned = true),
                ToneSpec("fade", "褪色", 0.0, 0.0, 0.5),
                ToneSpec("dehaze", "去雾", 0.0, 0.0, 100.0, scratchGroup = "dehaze", scratchBytesPerPixel = 8),
                ToneSpec("clarity", "清晰度", 0.0, 0.0, 100.0, scratchGroup = "lift", scratchBytesPerPixel = 8),
                ToneSpec("vignette", "暗角", 0.0, -100.0, 100.0),
                ToneSpec("denoise", "降噪", 0.0, 0.0, 100.0, scratchGroup = "denoise", scratchBytesPerPixel = 4),
                ToneSpec("lightLift", "补光", 0.0, 0.0, 100.0, scratchGroup = "lift", scratchBytesPerPixel = 8),
            ),
        )

    private fun nodes(document: RecipeDocument): List<JsonObject> {
        require(document.schemaSupported)
        return (document.root["nodes"] as JsonArray).values.map { it as JsonObject }
    }

    private fun tone(document: RecipeDocument): JsonObject? {
        val matching = nodes(document).filter { (it["type"] as JsonString).value == TYPE }
        require(matching.size <= 1) { "Only one global tone node is supported" }
        return matching.firstOrNull()
    }

    fun read(document: RecipeDocument): ToneParameters {
        val node = tone(document)
        val params = node?.get("params") as? JsonObject ?: JsonObject(emptyMap())
        val result =
            specs
                .map { spec ->
                    val value = params[spec.key]
                    val number =
                        if (value ==
                            null
                        ) {
                            spec.default
                        } else {
                            (value as? JsonNumber)?.value?.toDouble() ?: error("Invalid ${spec.key}")
                        }
                    require(number.isFinite() && number in spec.min..spec.max) { "Out of range ${spec.key}" }
                    if (spec.key == "monochrome") require(number == 0.0 || number == 1.0)
                    number
                }.toMutableList()
        val hsl = params["hsl"]
        if (hsl == null) {
            result.addAll(List(24) { 0.0 })
        } else {
            val values = (hsl as? JsonArray)?.values ?: error("Invalid HSL")
            require(values.size == 24)
            result.addAll(
                values.map {
                    val value =
                        (it as? JsonNumber)?.value?.toDouble() ?: error("Invalid HSL value")
                    require(value.isFinite() && value in -100.0..100.0)
                    value
                },
            )
        }
        val curve = parseCurve(params[CURVE_KEY])
        val channelCurves = CHANNEL_CURVE_KEYS.map { parseCurve(params[it]) }
        return ToneParameters(result, curve, channelCurves)
    }

    private fun parseCurve(raw: JsonValue?): List<ToneCurvePoint> =
        when (raw) {
            null -> ToneCurve.IDENTITY
            else -> {
                val entries = (raw as? JsonArray)?.values ?: error("Invalid curve")
                ToneCurve.validate(
                    entries.map { entry ->
                        val pair = (entry as? JsonArray)?.values ?: error("Invalid curve point")
                        require(pair.size == 2) { "Invalid curve point" }
                        val x = (pair[0] as? JsonNumber)?.value?.toDouble() ?: error("Invalid curve point")
                        val y = (pair[1] as? JsonNumber)?.value?.toDouble() ?: error("Invalid curve point")
                        ToneCurvePoint(x, y)
                    },
                )
            }
        }

    private fun curveJson(points: List<ToneCurvePoint>): JsonArray =
        JsonArray(
            ToneCurve.validate(points).map { point ->
                JsonArray(listOf(JsonNumber(point.x.toString()), JsonNumber(point.y.toString())))
            },
        )

    fun compile(document: RecipeDocument): ToneParameters {
        require(document.schemaSupported) { "Future recipe schema is unsupported" }
        for (section in listOf("develop", "canvas", "presentation")) {
            require((document.root[section] as JsonObject).members.isEmpty()) {
                "Unsupported $section"
            }
        }
        require(
            document.root.members.keys.all {
                it in setOf("schema", "develop", "nodes", "canvas", "presentation", "extensions")
            },
        ) { "Unknown recipe fields require a newer processor" }
        for (node in nodes(document).filter { (it["enabled"] as JsonBoolean).value }) {
            require((node["type"] as JsonString).value == TYPE && (node["nodeSchema"] as JsonNumber).value.intValueExact() == 1) {
                "Unsupported enabled node"
            }
            require((node["assets"] as JsonArray).values.isEmpty()) { "Unexpected tone assets" }
            require(
                node.members.keys.all {
                    it in setOf("instanceId", "type", "nodeSchema", "enabled", "params", "assets", "extensions")
                },
            ) { "Unknown enabled node fields" }
            require(
                (node["params"] as JsonObject).members.keys.all { key ->
                    key == "hsl" || key in CURVE_KEYS || specs.any { it.key == key }
                },
            ) { "Unknown enabled tone parameter" }
        }
        val active = tone(document)?.let { (it["enabled"] as JsonBoolean).value } ?: false
        return if (active) read(document) else read(RecipeDocument.empty())
    }

    fun copyBasic(
        target: RecipeDocument,
        template: RecipeDocument,
    ): RecipeDocument {
        require(target.writable && template.writable)
        val source = tone(template)
        val old = tone(target)
        require(old == null || (old["nodeSchema"] as JsonNumber).value.intValueExact() == 1)
        source?.let { node ->
            require((node["nodeSchema"] as JsonNumber).value.intValueExact() == 1 && (node["assets"] as JsonArray).values.isEmpty())
            require(node.members.keys.all { it in setOf("instanceId", "type", "nodeSchema", "enabled", "params", "assets", "extensions") })
            require((node["params"] as JsonObject).members.keys.all { key -> key == "hsl" || key in CURVE_KEYS || specs.any { it.key == key } })
        }
        val enabled = source?.let { (it["enabled"] as JsonBoolean).value } ?: false
        val sourceParameters = read(if (enabled) template else RecipeDocument.empty())
        val values = sourceParameters.toNative()
        val hsl = values.copyOfRange(ToneParameters.NativeLayout.HSL_START, ToneParameters.NativeLayout.HSL_START + ToneParameters.NativeLayout.HSL_COUNT)
        val patch =
            specs.mapIndexed { i, spec -> spec.key to JsonNumber(values[i].toString()) }.toMap() +
                ("hsl" to JsonArray(hsl.map { JsonNumber(it.toString()) })) +
                (CURVE_KEY to curveJson(sourceParameters.curve)) +
                CHANNEL_CURVE_KEYS.mapIndexed { channel, key ->
                    key to curveJson(sourceParameters.channelCurve(channel))
                }.toMap()
        val entries = nodes(target).toMutableList()
        val ids = entries.map { (it["instanceId"] as JsonString).value }.toSet()
        var id = INSTANCE
        var suffix = 0
        while (id in ids && old == null) {
            suffix++
            id = "$INSTANCE.batch.$suffix"
        }
        val fields =
            old?.members
                ?: mapOf(
                    "instanceId" to JsonString(id),
                    "type" to JsonString(TYPE),
                    "nodeSchema" to JsonNumber("1"),
                    "assets" to JsonArray(emptyList()),
                    "extensions" to JsonObject(emptyMap()),
                )
        val params = (old?.get("params") as? JsonObject)?.members ?: emptyMap()
        val replacement = JsonObject(fields + mapOf("enabled" to JsonBoolean(enabled), "params" to JsonObject(params + patch)))
        if (old == null) entries += replacement else entries[entries.indexOf(old)] = replacement
        return RecipeDocument.parse(JsonObject(target.root.members + ("nodes" to JsonArray(entries))).canonical()).also { read(it) }
    }

    fun update(
        document: RecipeDocument,
        key: String,
        value: Double,
    ): RecipeDocument {
        val spec = specs.single { it.key == key }
        require(value.isFinite() && value in spec.min..spec.max)
        if (key == "monochrome") require(value == 0.0 || value == 1.0)
        return merge(document, mapOf(key to JsonNumber(value.toString())))
    }

    fun updateHsl(
        document: RecipeDocument,
        values: List<Double>,
    ): RecipeDocument {
        require(values.size == 24 && values.all { it.isFinite() && it in -100.0..100.0 })
        return merge(document, mapOf("hsl" to JsonArray(values.map { JsonNumber(it.toString()) })))
    }

    fun updateCurve(
        document: RecipeDocument,
        points: List<ToneCurvePoint>,
    ): RecipeDocument = merge(document, mapOf(CURVE_KEY to curveJson(points)))

    fun updateChannelCurve(
        document: RecipeDocument,
        channel: Int,
        points: List<ToneCurvePoint>,
    ): RecipeDocument {
        require(channel in CHANNEL_CURVE_KEYS.indices)
        return merge(document, mapOf(CHANNEL_CURVE_KEYS[channel] to curveJson(points)))
    }

    private fun merge(
        document: RecipeDocument,
        patch: Map<String, JsonValue>,
    ): RecipeDocument {
        val old = tone(document)
        val parameters = (old?.get("params") as? JsonObject)?.members ?: emptyMap()
        val defaults = specs.associate { it.key to JsonNumber(it.default.toString()) } + ("hsl" to JsonArray(List(24) { JsonNumber("0") }))
        val node =
            JsonObject(
                (
                    old?.members ?: mapOf(
                        "instanceId" to JsonString(INSTANCE),
                        "type" to JsonString(TYPE),
                        "nodeSchema" to JsonNumber("1"),
                        "assets" to JsonArray(emptyList()),
                        "extensions" to JsonObject(emptyMap()),
                    )
                ) + mapOf("enabled" to JsonBoolean(true), "params" to JsonObject(defaults + parameters + patch)),
            )
        val entries = nodes(document).toMutableList()
        if (old == null) entries += node else entries[entries.indexOf(old)] = node
        val updated = RecipeDocument.parse(JsonObject(document.root.members + ("nodes" to JsonArray(entries))).canonical())
        read(updated)
        return updated
    }
}
