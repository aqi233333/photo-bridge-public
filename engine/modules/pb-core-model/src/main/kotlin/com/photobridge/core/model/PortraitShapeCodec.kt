package com.photobridge.core.model

import java.util.Collections
import java.util.UUID
import kotlin.math.abs

data class PortraitShapeParameters
    @JvmOverloads
    constructor(
        val smallFace: Double = 0.0,
        val faceWidth: Double = 0.0,
        val temple: Double = 0.0,
        val cheek: Double = 0.0,
        val jaw: Double = 0.0,
        val shortFace: Double = 0.0,
        val vFace: Double = 0.0,
        val chinLength: Double = 0.0,
        val chinTuck: Double = 0.0,
        val chinPoint: Double = 0.0,
        val doubleChin: Double = 0.0,
        val jawline: Double = 0.0,
    ) {
        init {
            require(
                listOf(smallFace, faceWidth, temple, cheek, jaw, shortFace, vFace, chinTuck, chinPoint, doubleChin, jawline).all {
                    it.isFinite() &&
                        it in 0.0..1.0
                },
            )
            require(chinLength.isFinite() && chinLength in -1.0..1.0)
        }

        val active get() =
            smallFace > .003 ||
                faceWidth > .003 ||
                temple > .003 ||
                cheek > .003 ||
                jaw > .003 ||
                shortFace > .003 ||
                vFace > .003 ||
                abs(chinLength) > .003 ||
                chinTuck > .003 ||
                chinPoint > .003 ||
                doubleChin > .003 ||
                jawline > .003
    }

data class PortraitShapeBinding(
    val personId: String,
    val faceId: String,
    val parameters: PortraitShapeParameters,
) {
    init {
        require(canonicalUuid(personId) && canonicalUuid(faceId))
    }
}

data class PortraitShapeSource(
    val sourceHash: String,
    val developHash: String,
    val baseProfile: String,
    val baseWidth: Int,
    val baseHeight: Int,
) {
    init {
        require(listOf(sourceHash, developHash).all { it.matches(Regex("[0-9a-f]{64}")) })
        require(baseProfile.isNotBlank() && baseProfile.length <= 4096)
        require(baseWidth in 1..PipelineLimits.MAX_DIMENSION && baseHeight in 1..PipelineLimits.MAX_DIMENSION)
    }
}

class PortraitShapeSpec
    @JvmOverloads
    constructor(
        val asset: PortraitAnalysisAsset,
        val source: PortraitShapeSource,
        bindings: List<PortraitShapeBinding>,
        val legacySkin: Boolean = false,
        val enabled: Boolean = true,
        val algorithmVersion: Int = 1,
    ) {
        val bindings: List<PortraitShapeBinding> = Collections.unmodifiableList(bindings.toList())

        init {
            require(algorithmVersion in 1..12)
            require(algorithmVersion >= 2 || this.bindings.all { it.parameters.faceWidth == 0.0 })
            require(algorithmVersion >= 3 || this.bindings.all { it.parameters.temple == 0.0 })
            require(algorithmVersion >= 4 || this.bindings.all { it.parameters.cheek == 0.0 })
            require(algorithmVersion >= 5 || this.bindings.all { it.parameters.jaw == 0.0 })
            require(algorithmVersion >= 6 || this.bindings.all { it.parameters.shortFace == 0.0 })
            require(algorithmVersion >= 7 || this.bindings.all { it.parameters.vFace == 0.0 })
            require(algorithmVersion >= 8 || this.bindings.all { it.parameters.chinLength == 0.0 })
            require(algorithmVersion >= 9 || this.bindings.all { it.parameters.chinTuck == 0.0 })
            require(algorithmVersion >= 10 || this.bindings.all { it.parameters.chinPoint == 0.0 })
            require(algorithmVersion >= 11 || this.bindings.all { it.parameters.doubleChin == 0.0 })
            require(algorithmVersion >= 12 || this.bindings.all { it.parameters.jawline == 0.0 })
            require(this.bindings.size in 1..8)
            require(
                this.bindings
                    .map { it.personId }
                    .distinct()
                    .size == this.bindings.size,
            )
            require(
                this.bindings
                    .map { it.faceId }
                    .distinct()
                    .size == this.bindings.size,
            )
        }
    }

private fun canonicalUuid(value: String) = runCatching { UUID.fromString(value).toString() == value }.getOrDefault(false)

object PortraitShapeCodec {
    const val TYPE = "portrait.shape"
    const val SCHEMA = 24
    const val LEGACY_SCHEMA = 1
    const val ALGORITHM = "photobridge-small-face-controls-boundary-pixels-v1"
    const val WIDTH_ALGORITHM = "photobridge-small-face-face-width-controls-boundary-pixels-v2"
    const val TEMPLE_ALGORITHM = "photobridge-small-face-face-width-temple-controls-boundary-pixels-v3"
    const val CHEEK_ALGORITHM = "photobridge-small-face-face-width-temple-cheek-controls-boundary-pixels-v4"
    const val JAW_ALGORITHM = "photobridge-small-face-face-width-temple-cheek-jaw-controls-boundary-pixels-v5"
    const val SHORT_FACE_ALGORITHM = "photobridge-small-face-face-width-temple-cheek-jaw-short-controls-boundary-pixels-v6"
    const val V_FACE_ALGORITHM = "photobridge-small-face-face-width-temple-cheek-jaw-short-vface-controls-boundary-pixels-v7"
    const val CHIN_LENGTH_ALGORITHM = "photobridge-small-face-face-width-temple-cheek-jaw-short-vface-chin-controls-boundary-pixels-v8"
    const val CHIN_TUCK_ALGORITHM = "photobridge-small-face-face-width-temple-cheek-jaw-short-vface-chin-tuck-controls-boundary-pixels-v9"
    const val CHIN_POINT_ALGORITHM = "photobridge-small-face-face-width-temple-cheek-jaw-short-vface-chin-tuck-point-controls-boundary-pixels-v10"
    const val DOUBLE_CHIN_ALGORITHM =
        "photobridge-small-face-face-width-temple-cheek-jaw-short-vface-chin-tuck-point-double-controls-boundary-pixels-v11"
    const val JAWLINE_ALGORITHM =
        "photobridge-small-face-face-width-temple-cheek-jaw-short-vface-chin-tuck-point-double-jawline-controls-boundary-pixels-v12"
    const val GRID = "photobridge-local-idw-boundary-pixels-v1"
    const val COMPOSITION = "ordered-person-grids-single-sample-v1"
    const val SAMPLING = "srgb8-ordered-warp-once-bilinear-premultiplied-clamp-v2"
    const val PIPELINE = "srgb8-tone-ordered-warp-base-local-style-output-finish-v2"
    const val LEGACY_SKIN_PIPELINE = "srgb8-legacy-skin-before-tone-ordered-warp-base-local-style-output-finish-v3"
    const val ORDER = "declared-person-order-v1"
    private val profile =
        mapOf(
            "algorithm" to ALGORITHM,
            "grid" to GRID,
            "composition" to COMPOSITION,
            "sampling" to SAMPLING,
            "pipeline" to PIPELINE,
            "order" to ORDER,
        )
    private val nodeKeys = setOf("instanceId", "type", "nodeSchema", "enabled", "params", "assets", "extensions")

    private fun nodes(document: RecipeDocument): List<JsonObject> {
        require(document.schemaSupported)
        return (document.root["nodes"] as JsonArray).values.map { it as JsonObject }
    }

    private fun node(document: RecipeDocument): JsonObject? {
        val matches = nodes(document).filter { it["type"] == JsonString(TYPE) }
        require(matches.size <= 1)
        return matches.singleOrNull()
    }

    fun read(document: RecipeDocument): PortraitShapeSpec? {
        val n = node(document) ?: return null
        val schema = (n["nodeSchema"] as JsonNumber).value.intValueExact()
        require(n.members.keys == nodeKeys && schema in LEGACY_SCHEMA..SCHEMA)
        val version =
            if (schema <=
                2
            ) {
                1
            } else if (schema <=
                4
            ) {
                2
            } else if (schema <=
                6
            ) {
                3
            } else if (schema <=
                8
            ) {
                4
            } else if (schema <=
                10
            ) {
                5
            } else if (schema <=
                12
            ) {
                6
            } else if (schema <=
                14
            ) {
                7
            } else if (schema <= 16) {
                8
            } else if (schema <= 18) {
                9
            } else if (schema <= 20) {
                10
            } else if (schema <= 22) {
                11
            } else {
                12
            }
        val legacySkin = schema % 2 == 0
        val p = n["params"] as JsonObject
        require(p.members.keys == profile.keys + setOf("source", "bindings"))
        profile.forEach { (key, value) ->
            require(
                p[key] ==
                    JsonString(
                        when {
                            key == "pipeline" && legacySkin -> LEGACY_SKIN_PIPELINE
                            key == "algorithm" && version == 2 -> WIDTH_ALGORITHM
                            key == "algorithm" && version == 3 -> TEMPLE_ALGORITHM
                            key == "algorithm" && version == 4 -> CHEEK_ALGORITHM
                            key == "algorithm" && version == 5 -> JAW_ALGORITHM
                            key == "algorithm" && version == 6 -> SHORT_FACE_ALGORITHM
                            key == "algorithm" && version == 7 -> V_FACE_ALGORITHM
                            key == "algorithm" && version == 8 -> CHIN_LENGTH_ALGORITHM
                            key == "algorithm" && version == 9 -> CHIN_TUCK_ALGORITHM
                            key == "algorithm" && version == 10 -> CHIN_POINT_ALGORITHM
                            key == "algorithm" && version == 11 -> DOUBLE_CHIN_ALGORITHM
                            key == "algorithm" && version == 12 -> JAWLINE_ALGORITHM
                            else -> value
                        },
                    ),
            )
        }
        val source = p["source"] as JsonObject
        require(source.members.keys == setOf("sourceHash", "developHash", "baseProfile", "baseWidth", "baseHeight"))

        fun text(
            o: JsonObject,
            key: String,
        ) = (o[key] as JsonString).value

        fun integer(
            o: JsonObject,
            key: String,
        ) = (o[key] as JsonNumber).value.intValueExact()
        val identity =
            PortraitShapeSource(
                text(source, "sourceHash"),
                text(source, "developHash"),
                text(source, "baseProfile"),
                integer(source, "baseWidth"),
                integer(source, "baseHeight"),
            )
        val refs = (n["assets"] as JsonArray).values
        require(refs.size == 1)
        val ref = refs.single() as JsonObject
        require(ref.members.keys == setOf("kind", "versionId", "hash", "name") && ref["kind"] == JsonString("PORTRAIT_ANALYSIS"))
        val asset = PortraitAnalysisAsset(text(ref, "versionId"), text(ref, "name"), text(ref, "hash"))
        val values = (p["bindings"] as JsonArray).values
        require(values.size in 1..8)
        val bindings =
            values.map {
                val b = it as JsonObject
                require(b.members.keys == setOf("personId", "faceId", "shape"))
                val shape = b["shape"] as JsonObject
                require(
                    shape.members.keys ==
                        (
                            when (version) {
                                1 -> setOf("smallFace")
                                2 -> setOf("smallFace", "faceWidth")
                                3 -> setOf("smallFace", "faceWidth", "temple")
                                4 -> setOf("smallFace", "faceWidth", "temple", "cheek")
                                5 -> setOf("smallFace", "faceWidth", "temple", "cheek", "jaw")
                                6 -> setOf("smallFace", "faceWidth", "temple", "cheek", "jaw", "shortFace")
                                7 -> setOf("smallFace", "faceWidth", "temple", "cheek", "jaw", "shortFace", "vFace")
                                8 -> setOf("smallFace", "faceWidth", "temple", "cheek", "jaw", "shortFace", "vFace", "chinLength")
                                9 ->
                                    setOf(
                                        "smallFace",
                                        "faceWidth",
                                        "temple",
                                        "cheek",
                                        "jaw",
                                        "shortFace",
                                        "vFace",
                                        "chinLength",
                                        "chinTuck",
                                    )
                                10 ->
                                    setOf(
                                        "smallFace",
                                        "faceWidth",
                                        "temple",
                                        "cheek",
                                        "jaw",
                                        "shortFace",
                                        "vFace",
                                        "chinLength",
                                        "chinTuck",
                                        "chinPoint",
                                    )
                                11 ->
                                    setOf(
                                        "smallFace",
                                        "faceWidth",
                                        "temple",
                                        "cheek",
                                        "jaw",
                                        "shortFace",
                                        "vFace",
                                        "chinLength",
                                        "chinTuck",
                                        "chinPoint",
                                        "doubleChin",
                                    )
                                else ->
                                    setOf(
                                        "smallFace",
                                        "faceWidth",
                                        "temple",
                                        "cheek",
                                        "jaw",
                                        "shortFace",
                                        "vFace",
                                        "chinLength",
                                        "chinTuck",
                                        "chinPoint",
                                        "doubleChin",
                                        "jawline",
                                    )
                            }
                        ),
                )

                fun amount(key: String): Double {
                    val value = (shape[key] as JsonNumber).value
                    require(value >= java.math.BigDecimal.ZERO && value <= java.math.BigDecimal.ONE)
                    return value.toDouble()
                }

                fun signed(key: String): Double {
                    val value = (shape[key] as JsonNumber).value
                    require(
                        value >=
                            java.math.BigDecimal.ONE
                                .negate() &&
                            value <= java.math.BigDecimal.ONE,
                    )
                    return value.toDouble()
                }
                PortraitShapeBinding(
                    text(b, "personId"),
                    text(b, "faceId"),
                    PortraitShapeParameters(
                        amount("smallFace"),
                        if (version >=
                            2
                        ) {
                            amount("faceWidth")
                        } else {
                            0.0
                        },
                        if (version >=
                            3
                        ) {
                            amount("temple")
                        } else {
                            0.0
                        },
                        if (version >=
                            4
                        ) {
                            amount("cheek")
                        } else {
                            0.0
                        },
                        if (version >=
                            5
                        ) {
                            amount("jaw")
                        } else {
                            0.0
                        },
                        if (version >=
                            6
                        ) {
                            amount("shortFace")
                        } else {
                            0.0
                        },
                        if (version >=
                            7
                        ) {
                            amount("vFace")
                        } else {
                            0.0
                        },
                        if (version >=
                            8
                        ) {
                            signed("chinLength")
                        } else {
                            0.0
                        },
                        if (version >=
                            9
                        ) {
                            amount("chinTuck")
                        } else {
                            0.0
                        },
                        if (version >=
                            10
                        ) {
                            amount("chinPoint")
                        } else {
                            0.0
                        },
                        if (version >=
                            11
                        ) {
                            amount("doubleChin")
                        } else {
                            0.0
                        },
                        if (version >= 12) amount("jawline") else 0.0,
                    ),
                )
            }
        return PortraitShapeSpec(asset, identity, bindings, legacySkin, (n["enabled"] as JsonBoolean).value, version)
    }

    fun enabled(document: RecipeDocument): Boolean {
        read(document)
        return node(document)?.let { (it["enabled"] as JsonBoolean).value } ?: false
    }

    fun without(document: RecipeDocument) = update(document, null)

    fun update(
        document: RecipeDocument,
        spec: PortraitShapeSpec?,
    ): RecipeDocument {
        read(document)
        val old = node(document)
        if (old == null && spec == null) return document
        val replacement =
            spec?.let {
                val source = it.source
                val params = profile.mapValues { (_, value) -> JsonString(value) }.toMutableMap<String, JsonValue>()
                if (it.legacySkin) params["pipeline"] = JsonString(LEGACY_SKIN_PIPELINE)
                if (it.algorithmVersion == 2) params["algorithm"] = JsonString(WIDTH_ALGORITHM)
                if (it.algorithmVersion == 3) params["algorithm"] = JsonString(TEMPLE_ALGORITHM)
                if (it.algorithmVersion == 4) params["algorithm"] = JsonString(CHEEK_ALGORITHM)
                if (it.algorithmVersion == 5) params["algorithm"] = JsonString(JAW_ALGORITHM)
                if (it.algorithmVersion == 6) params["algorithm"] = JsonString(SHORT_FACE_ALGORITHM)
                if (it.algorithmVersion == 7) params["algorithm"] = JsonString(V_FACE_ALGORITHM)
                if (it.algorithmVersion == 8) params["algorithm"] = JsonString(CHIN_LENGTH_ALGORITHM)
                if (it.algorithmVersion == 9) params["algorithm"] = JsonString(CHIN_TUCK_ALGORITHM)
                if (it.algorithmVersion == 10) params["algorithm"] = JsonString(CHIN_POINT_ALGORITHM)
                if (it.algorithmVersion == 11) params["algorithm"] = JsonString(DOUBLE_CHIN_ALGORITHM)
                if (it.algorithmVersion == 12) params["algorithm"] = JsonString(JAWLINE_ALGORITHM)
                params["source"] =
                    JsonObject(
                        mapOf(
                            "sourceHash" to JsonString(source.sourceHash),
                            "developHash" to JsonString(source.developHash),
                            "baseProfile" to JsonString(source.baseProfile),
                            "baseWidth" to JsonNumber(source.baseWidth.toString()),
                            "baseHeight" to JsonNumber(source.baseHeight.toString()),
                        ),
                    )
                params["bindings"] =
                    JsonArray(
                        it.bindings.map { b ->
                            JsonObject(
                                mapOf(
                                    "personId" to JsonString(b.personId),
                                    "faceId" to JsonString(b.faceId),
                                    "shape" to
                                        JsonObject(
                                            mapOf("smallFace" to JsonNumber(b.parameters.smallFace.toString())) +
                                                (
                                                    if (it.algorithmVersion >=
                                                        2
                                                    ) {
                                                        mapOf("faceWidth" to JsonNumber(b.parameters.faceWidth.toString()))
                                                    } else {
                                                        emptyMap()
                                                    }
                                                ) +
                                                (
                                                    if (it.algorithmVersion >=
                                                        3
                                                    ) {
                                                        mapOf("temple" to JsonNumber(b.parameters.temple.toString()))
                                                    } else {
                                                        emptyMap()
                                                    }
                                                ) +
                                                (
                                                    if (it.algorithmVersion >=
                                                        4
                                                    ) {
                                                        mapOf("cheek" to JsonNumber(b.parameters.cheek.toString()))
                                                    } else {
                                                        emptyMap()
                                                    }
                                                ) +
                                                (
                                                    if (it.algorithmVersion >=
                                                        5
                                                    ) {
                                                        mapOf("jaw" to JsonNumber(b.parameters.jaw.toString()))
                                                    } else {
                                                        emptyMap()
                                                    }
                                                ) +
                                                (
                                                    if (it.algorithmVersion >=
                                                        6
                                                    ) {
                                                        mapOf("shortFace" to JsonNumber(b.parameters.shortFace.toString()))
                                                    } else {
                                                        emptyMap()
                                                    }
                                                ) +
                                                (
                                                    if (it.algorithmVersion >=
                                                        7
                                                    ) {
                                                        mapOf("vFace" to JsonNumber(b.parameters.vFace.toString()))
                                                    } else {
                                                        emptyMap()
                                                    }
                                                ) +
                                                (
                                                    if (it.algorithmVersion >=
                                                        8
                                                    ) {
                                                        mapOf("chinLength" to JsonNumber(b.parameters.chinLength.toString()))
                                                    } else {
                                                        emptyMap()
                                                    }
                                                ) +
                                                (
                                                    if (it.algorithmVersion >=
                                                        9
                                                    ) {
                                                        mapOf("chinTuck" to JsonNumber(b.parameters.chinTuck.toString()))
                                                    } else {
                                                        emptyMap()
                                                    }
                                                ) +
                                                (
                                                    if (it.algorithmVersion >=
                                                        10
                                                    ) {
                                                        mapOf("chinPoint" to JsonNumber(b.parameters.chinPoint.toString()))
                                                    } else {
                                                        emptyMap()
                                                    }
                                                ) +
                                                (
                                                    if (it.algorithmVersion >=
                                                        11
                                                    ) {
                                                        mapOf("doubleChin" to JsonNumber(b.parameters.doubleChin.toString()))
                                                    } else {
                                                        emptyMap()
                                                    }
                                                ) +
                                                (
                                                    if (it.algorithmVersion >=
                                                        12
                                                    ) {
                                                        mapOf("jawline" to JsonNumber(b.parameters.jawline.toString()))
                                                    } else {
                                                        emptyMap()
                                                    }
                                                ),
                                        ),
                                ),
                            )
                        },
                    )
                JsonObject(
                    mapOf(
                        "instanceId" to (old?.get("instanceId") ?: JsonString(UUID.randomUUID().toString())),
                        "type" to JsonString(TYPE),
                        "nodeSchema" to
                            JsonNumber(
                                (
                                    (
                                        if (it.algorithmVersion ==
                                            1
                                        ) {
                                            1
                                        } else if (it.algorithmVersion ==
                                            2
                                        ) {
                                            3
                                        } else if (it.algorithmVersion ==
                                            3
                                        ) {
                                            5
                                        } else if (it.algorithmVersion ==
                                            4
                                        ) {
                                            7
                                        } else if (it.algorithmVersion ==
                                            5
                                        ) {
                                            9
                                        } else if (it.algorithmVersion ==
                                            6
                                        ) {
                                            11
                                        } else if (it.algorithmVersion ==
                                            7
                                        ) {
                                            13
                                        } else if (it.algorithmVersion ==
                                            8
                                        ) {
                                            15
                                        } else if (it.algorithmVersion ==
                                            9
                                        ) {
                                            17
                                        } else if (it.algorithmVersion == 10) {
                                            19
                                        } else if (it.algorithmVersion == 11) {
                                            21
                                        } else {
                                            23
                                        }
                                    ) +
                                        (if (it.legacySkin) 1 else 0)
                                ).toString(),
                            ),
                        "enabled" to JsonBoolean(it.enabled),
                        "params" to JsonObject(params),
                        "extensions" to (old?.get("extensions") ?: JsonObject(emptyMap())),
                        "assets" to
                            JsonArray(
                                listOf(
                                    JsonObject(
                                        mapOf(
                                            "kind" to JsonString("PORTRAIT_ANALYSIS"),
                                            "versionId" to JsonString(it.asset.versionId),
                                            "hash" to JsonString(it.asset.hash),
                                            "name" to JsonString(it.asset.name),
                                        ),
                                    ),
                                ),
                            ),
                    ),
                )
            }
        val all = nodes(document).mapNotNull { if (it === old) replacement else it }.toMutableList()
        if (old == null && replacement != null) all.add(replacement)
        return RecipeDocument.parse(JsonObject(document.root.members + ("nodes" to JsonArray(all))).canonical())
    }
}
