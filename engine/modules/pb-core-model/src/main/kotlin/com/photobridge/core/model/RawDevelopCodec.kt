package com.photobridge.core.model
import com.photobridge.core.model.dcp.DcpReference

data class RawDevelopSpec(
    val exposureEv: Double = 0.0,
    val red: Double = 1.0,
    val green: Double = 1.0,
    val blue: Double = 1.0,
    val lowLight: Boolean = false,
    val profile: DcpReference? = null,
    val kelvin: KelvinTintWhitePoint? = null,
    val auto: AutoWhiteBalanceSelection? = null,
) {
    init {
        require(exposureEv.isFinite() && exposureEv in -3.0..3.0)
        require(listOf(red, green, blue).all { it.isFinite() && it in GAIN_MIN..GAIN_MAX })
        if (auto != null) {
            require(kelvin != null && auto.kelvin == kelvin) { "AUTO_WB_REQUIRES_KELVIN" }
        }
        if (kelvin != null) {
            val resolved = KelvinWhiteBalance.linearGains(kelvin)
            require(
                kotlin.math.abs(resolved.r - red) <= 1e-9 && kotlin.math.abs(resolved.b - blue) <= 1e-9 && green == 1.0,
            ) { "KELVIN_GAINS_MISMATCH" }
        }
    }

    companion object {
        const val GAIN_MIN = 0.2
        const val GAIN_MAX = 40.0
    }
}

object RawDevelopCodec {
    val specs =
        listOf(
            ToneSpec("raw.ev", "RAW显影曝光 EV", 0.0, -3.0, 3.0),
            ToneSpec("raw.red", "RAW白平衡 · 相对机内红增益", 1.0, RawDevelopSpec.GAIN_MIN, RawDevelopSpec.GAIN_MAX),
            ToneSpec("raw.green", "RAW白平衡 · 相对机内绿增益", 1.0, RawDevelopSpec.GAIN_MIN, RawDevelopSpec.GAIN_MAX),
            ToneSpec("raw.blue", "RAW白平衡 · 相对机内蓝增益", 1.0, RawDevelopSpec.GAIN_MIN, RawDevelopSpec.GAIN_MAX),
            ToneSpec("raw.dcpMix", "DCP第二标定权重（0=第一，1=第二）", 1.0, 0.0, 1.0),
        )

    fun present(document: RecipeDocument) = (document.root["develop"] as JsonObject)["raw"] != null

    fun read(document: RecipeDocument): RawDevelopSpec {
        require(document.schemaSupported)
        val node =
            (document.root["develop"] as JsonObject)["raw"] as? JsonObject ?: run {
                require(!present(document))
                return RawDevelopSpec()
            }
        require(
            node.members.keys ==
                setOf(
                    "schema",
                    "decoder",
                    "demosaic",
                    "whiteBalance",
                    "exposureEv",
                    "lowLight",
                    "profile",
                    "workingSpace",
                    "shoulder",
                ),
        )
        require((node["schema"] as JsonNumber).value.intValueExact() == 1)

        fun fixed(
            key: String,
            value: String,
        ) {
            require((node[key] as JsonString).value == value) { "Unsupported RAW $key" }
        }
        fixed("decoder", "libraw-0.21.4")
        fixed("demosaic", "AHD_V1")
        val profile =
            when (val value = node["profile"]) {
                is JsonString -> {
                    require(value.value == "LIBRAW_MATRIX_V1")
                    null
                }
                is JsonObject -> {
                    require(
                        value.members.keys - setOf("modelKey", "matrixMixReason") ==
                            setOf("kind", "versionId", "hash", "name", "cameraModel", "sourceMake", "sourceModel", "matrixMix", "reason"),
                    )

                    fun text(key: String) = (value[key] as JsonString).value
                    require(text("kind") == "DCP_PHOTOBRIDGE_V1")
                    DcpReference(
                        text("versionId"),
                        text("hash"),
                        text("name"),
                        text("cameraModel"),
                        text("sourceMake"),
                        text("sourceModel"),
                        (value["matrixMix"] as JsonNumber).value.toDouble(),
                        text("reason"),
                        if (value["matrixMixReason"] ==
                            null
                        ) {
                            "FIXED_VALUE"
                        } else {
                            text("matrixMixReason")
                        },
                    ).also {
                        if (value["modelKey"] != null) require(text("modelKey") == it.modelKey)
                    }
                }
                else -> error("Unsupported RAW profile")
            }
        fixed("workingSpace", "StandardSrgb8")
        fixed("shoulder", "PHOTOBRIDGE_KNEE075_V1")
        val wb = node["whiteBalance"] as JsonObject
        val gains = (wb["gains"] as JsonArray).values.map { (it as JsonNumber).value.toDouble() }
        require(gains.size == 3)
        var kelvinAuto: AutoWhiteBalanceSelection? = null
        val kelvin =
            when (val mode = (wb["mode"] as JsonString).value) {
                "CAMERA_RELATIVE_RGB_V1" -> {
                    require(wb.members.keys == setOf("mode", "gains")) { "Unsupported legacy white balance" }
                    null
                }
                "KELVIN_TINT_V1" -> {
                    require(
                        wb.members.keys == setOf("mode", "gains", "kelvin", "tint", "algorithm") ||
                            wb.members.keys == setOf("mode", "gains", "kelvin", "tint", "algorithm", "auto"),
                    ) { "Unsupported Kelvin white balance" }
                    val spec =
                        KelvinTintWhitePoint((wb["kelvin"] as JsonNumber).value.toDouble(), (wb["tint"] as JsonNumber).value.toDouble())
                    require((wb["algorithm"] as JsonString).value == KelvinTintWhitePoint.ALGORITHM) { "KELVIN_ALGORITHM_UNSUPPORTED" }
                    kelvinAuto =
                        wb["auto"]?.let { node ->
                            node as JsonObject
                            require(node.members.keys == setOf("method", "cct", "reason")) { "Unsupported auto white balance" }
                            require((node["cct"] as JsonNumber).value.toDouble() == spec.kelvin) { "AUTO_WB_KELVIN_MISMATCH" }
                            AutoWhiteBalanceSelection(spec, ((node["method"] as JsonString).value), ((node["reason"] as JsonString).value))
                        }
                    val resolved = KelvinWhiteBalance.linearGains(spec)
                    require(
                        kotlin.math.abs(
                            resolved.r - gains[0],
                        ) <= 1e-9 &&
                            kotlin.math.abs(1.0 - gains[1]) <= 1e-9 &&
                            kotlin.math.abs(resolved.b - gains[2]) <= 1e-9,
                    ) { "KELVIN_GAINS_NOT_FIXED" }
                    spec
                }
                else -> error("Unsupported RAW white balance mode")
            }
        return RawDevelopSpec(
            (node["exposureEv"] as JsonNumber).value.toDouble(),
            gains[0],
            gains[1],
            gains[2],
            (node["lowLight"] as JsonBoolean).value,
            profile,
            kelvin,
            kelvinAuto,
        )
    }

    private fun whiteBalanceNode(spec: RawDevelopSpec) =
        JsonObject(
            buildMap {
                if (spec.kelvin != null) {
                    put("mode", JsonString("KELVIN_TINT_V1"))
                    put("kelvin", JsonNumber(spec.kelvin.kelvin.toString()))
                    put("tint", JsonNumber(spec.kelvin.tint.toString()))
                    put("algorithm", JsonString(KelvinTintWhitePoint.ALGORITHM))
                    put("gains", JsonArray(listOf(spec.red, spec.green, spec.blue).map { JsonNumber(it.toString()) }))
                    spec.auto?.let { auto ->
                        put(
                            "auto",
                            JsonObject(
                                mapOf(
                                    "method" to JsonString(auto.method),
                                    "cct" to JsonNumber(auto.kelvin.kelvin.toString()),
                                    "reason" to JsonString(auto.reason),
                                ),
                            ),
                        )
                    }
                } else {
                    put("mode", JsonString("CAMERA_RELATIVE_RGB_V1"))
                    put("gains", JsonArray(listOf(spec.red, spec.green, spec.blue).map { JsonNumber(it.toString()) }))
                }
            },
        )

    fun write(
        document: RecipeDocument,
        spec: RawDevelopSpec,
    ): RecipeDocument {
        read(document)
        val raw =
            JsonObject(
                mapOf(
                    "schema" to JsonNumber("1"),
                    "decoder" to JsonString("libraw-0.21.4"),
                    "demosaic" to JsonString("AHD_V1"),
                    "whiteBalance" to whiteBalanceNode(spec),
                    "exposureEv" to JsonNumber(spec.exposureEv.toString()),
                    "lowLight" to JsonBoolean(spec.lowLight),
                    "profile" to (
                        spec.profile?.let { ref ->
                            JsonObject(
                                mapOf(
                                    "kind" to JsonString("DCP_PHOTOBRIDGE_V1"),
                                    "versionId" to JsonString(ref.versionId),
                                    "hash" to JsonString(ref.hash),
                                    "name" to JsonString(ref.name),
                                    "cameraModel" to JsonString(ref.cameraModel),
                                    "sourceMake" to JsonString(ref.sourceMake),
                                    "sourceModel" to JsonString(ref.sourceModel),
                                    "modelKey" to JsonString(ref.modelKey),
                                    "matrixMix" to JsonNumber(ref.matrixMix.toString()),
                                    "matrixMixReason" to JsonString(ref.matrixMixReason),
                                    "reason" to JsonString(ref.reason),
                                ),
                            )
                        }
                            ?: JsonString("LIBRAW_MATRIX_V1")
                    ),
                    "workingSpace" to JsonString("StandardSrgb8"),
                    "shoulder" to JsonString("PHOTOBRIDGE_KNEE075_V1"),
                ),
            )
        val develop = document.root["develop"] as JsonObject
        return RecipeDocument.parse(
            JsonObject(document.root.members + ("develop" to JsonObject(develop.members + ("raw" to raw)))).canonical(),
        )
    }

    fun withKelvin(
        document: RecipeDocument,
        kelvin: Double,
        tint: Double,
    ): RecipeDocument {
        val old = read(document)
        val spec = KelvinTintWhitePoint(kelvin, tint)
        val gains = KelvinWhiteBalance.linearGains(spec)
        return write(document, old.copy(red = gains.r, green = 1.0, blue = gains.b, kelvin = spec, auto = null))
    }

    fun withAutoKelvin(
        document: RecipeDocument,
        selection: AutoWhiteBalanceSelection,
    ): RecipeDocument {
        val old = read(document)
        val gains = KelvinWhiteBalance.linearGains(selection.kelvin)
        return write(document, old.copy(red = gains.r, green = 1.0, blue = gains.b, kelvin = selection.kelvin, auto = selection))
    }

    fun toCameraRelative(document: RecipeDocument): RecipeDocument = write(document, read(document).copy(kelvin = null, auto = null))

    fun update(
        document: RecipeDocument,
        key: String,
        value: Double,
    ): RecipeDocument {
        val old = read(document)
        if (old.kelvin != null && key != "raw.ev" && key != "raw.dcpMix") error("KELVIN_WHITE_BALANCE_LOCKED")
        return write(
            document,
            when (key) {
                "raw.ev" -> old.copy(exposureEv = value)
                "raw.red" -> old.copy(red = value)
                "raw.green" -> old.copy(green = value)
                "raw.blue" -> old.copy(blue = value)
                "raw.dcpMix" ->
                    old.copy(
                        profile = checkNotNull(old.profile) { "Select a DCP first" }.copy(matrixMix = value, matrixMixReason = "USER"),
                    )
                else -> error("Unknown RAW parameter")
            },
        )
    }

    fun value(
        spec: RawDevelopSpec,
        key: String,
    ) = when (key) {
        "raw.ev" -> spec.exposureEv
        "raw.red" -> spec.red
        "raw.green" -> spec.green
        "raw.blue" -> spec.blue
        "raw.dcpMix" ->
            spec.profile?.matrixMix
                ?: 1.0
        ; else -> error("Unknown RAW parameter")
    }

    fun withoutRaw(document: RecipeDocument): RecipeDocument {
        read(document)
        return forPostDevelopStages(document)
    }

    fun forPostDevelopStages(document: RecipeDocument): RecipeDocument {
        val develop = document.root["develop"] as? JsonObject ?: return document
        if (develop["raw"] == null) return document
        return RecipeDocument.parse(JsonObject(document.root.members + ("develop" to JsonObject(develop.members - "raw"))).canonical())
    }
}
