package com.photobridge.core.model

import java.util.Collections
import java.util.UUID

data class PortraitSkinBinding(
    val personId: String,
    val faceId: String,
    val parameters: PortraitSkinParameters,
) {
    init {
        require(UUID.fromString(personId).toString() == personId)
        require(UUID.fromString(faceId).toString() == faceId)
    }
}

class PortraitSkinSpec
    @JvmOverloads
    constructor(
        val asset: PortraitAnalysisAsset,
        bindings: List<PortraitSkinBinding>,
        val enabled: Boolean = true,
        val autoHealVersion: Int = 3,
        val wrinkleVersion: Int = 3,
        val detailVersion: Int = 0,
    ) {
        val bindings: List<PortraitSkinBinding> = Collections.unmodifiableList(bindings.toList())

        init {
            require(autoHealVersion in 1..3 && wrinkleVersion in 1..4 && detailVersion in 0..4)
            require(wrinkleVersion >= 2 || bindings.all { it.parameters.glabella == 0.0 })
            require(wrinkleVersion >= 3 || bindings.all { it.parameters.nasolabial == 0.0 })
            require(wrinkleVersion >= 4 || bindings.all { it.parameters.eyeWrinkle == 0.0 })
            require(detailVersion >= 1 || bindings.all { it.parameters.darkCircle == 0.0 })
            require(detailVersion >= 2 || bindings.all { it.parameters.teeth == 0.0 })
            require(detailVersion >= 3 || bindings.all { it.parameters.sclera == 0.0 })
            require(detailVersion >= 4 || bindings.all { it.parameters.eyeClarity == 0.0 })
            require(bindings.size in 1..8 && bindings.map { it.faceId }.distinct().size == bindings.size)
            require(bindings.map { it.personId }.distinct().size == bindings.size)
        }
    }

object PortraitCodec {
    const val TYPE = "portrait.skin"
    const val ALGORITHM = "photobridge-skin-guided-srgb8-mask-edge2048-base-centers-v1;face-id-order-before-tone-v1"

    const val ALGORITHM2 = "photobridge-skin-guided-srgb8-mask-edge2048-base-centers-v1;face-id-order-before-tone-v1;auto-blemish-hard-v1"

    const val ALGORITHM3 = "photobridge-skin-guided-srgb8-mask-edge2048-base-centers-v1;face-id-order-before-tone-v1;auto-blemish-v2"

    const val ALGORITHM4 = "photobridge-skin-guided-srgb8-mask-edge2048-base-centers-v1;face-id-order-before-tone-v1;auto-blemish-v3"
    const val ALGORITHM5 = "photobridge-skin-guided-srgb8-mask-edge2048-base-centers-v1;face-id-order-before-tone-v1;forehead-region0-v1"
    const val FOREHEAD_FACE_PROFILE =
        "face478;sha256=64184e229b263107bc2b804c6625db1341ff2bb731874b0bcc2fe6544e0bc9ff;mediapipe-1.1.1-cpu-image;max8-conf0.5;" +
            "exif-base-jpeg95-max512-v1"
    const val ALGORITHM6 =
        "photobridge-skin-guided-srgb8-mask-edge2048-base-centers-v1;face-id-order-before-tone-v1;forehead-region0-v1;glabella-region1-v1;" +
            "regions-valid-v2"
    const val ALGORITHM7 =
        "photobridge-skin-guided-srgb8-mask-edge2048-base-centers-v1;face-id-order-before-tone-v1;forehead-region0-v1;glabella-region1-v1;" +
            "nasolabial-regions2-3-v1;regions-valid-v3"

    const val ALGORITHM8 =
        "photobridge-skin-guided-srgb8-mask-edge2048-base-centers-v1;face-id-order-before-tone-v1;forehead-region0-v1;glabella-region1-v1;" +
            "nasolabial-regions2-3-v1;eye-wrinkle-regions4-5-v1;regions-valid-v4"

    const val ALGORITHM9 =
        "photobridge-skin-guided-srgb8-mask-edge2048-base-centers-v1;face-id-order-before-tone-v1;forehead-region0-v1;glabella-region1-v1;" +
            "nasolabial-regions2-3-v1;eye-wrinkle-regions4-5-v1;dark-circle-under-eye-v1;regions-valid-v5"

    const val ALGORITHM10 =
        "photobridge-skin-guided-srgb8-mask-edge2048-base-centers-v1;face-id-order-before-tone-v1;forehead-region0-v1;glabella-region1-v1;" +
            "nasolabial-regions2-3-v1;eye-wrinkle-regions4-5-v1;dark-circle-under-eye-v1;teeth-whiten-mouth-polygon-v1;regions-valid-v6"

    const val ALGORITHM11 =
        "photobridge-skin-guided-srgb8-mask-edge2048-base-centers-v1;face-id-order-before-tone-v1;forehead-region0-v1;glabella-region1-v1;" +
            "nasolabial-regions2-3-v1;eye-wrinkle-regions4-5-v1;dark-circle-under-eye-v1;teeth-whiten-mouth-polygon-v1;" +
            "sclera-eye-whiten-v1;regions-valid-v7"

    const val ALGORITHM12 =
        "photobridge-skin-guided-srgb8-mask-edge2048-base-centers-v1;face-id-order-before-tone-v1;forehead-region0-v1;glabella-region1-v1;" +
            "nasolabial-regions2-3-v1;eye-wrinkle-regions4-5-v1;dark-circle-under-eye-v1;teeth-whiten-mouth-polygon-v1;" +
            "sclera-eye-whiten-v1;eye-clarity-highpass-v1;regions-valid-v8"
    const val SCHEMA = 13
    const val LEGACY_SCHEMA = 1
    private val parameterKeys =
        listOf("smooth", "texture", "whiten", "rosy", "temperature", "unify", "matte", "clarity", "faceAmount", "neckAmount")
    private val parameterKeys3 = parameterKeys + listOf("heal")
    private val parameterKeys4 = parameterKeys3 + listOf("healTone")
    private val parameterKeys6 = parameterKeys4 + listOf("forehead")
    private val parameterKeys7 = parameterKeys6 + listOf("glabella")
    private val parameterKeys8 = parameterKeys7 + listOf("nasolabial")
    private val parameterKeys9 = parameterKeys8 + listOf("eyeWrinkle")
    private val parameterKeys10 = parameterKeys9 + listOf("darkCircle")
    private val parameterKeys11 = parameterKeys10 + listOf("teeth")
    private val parameterKeys12 = parameterKeys11 + listOf("sclera")
    private val parameterKeys13 = parameterKeys12 + listOf("eyeClarity")
    private val healAlgorithms = listOf("auto-blemish-hard-v1", "auto-blemish-v2", "auto-blemish-v3")

    private fun nodes(document: RecipeDocument): List<JsonObject> {
        require(document.schemaSupported)
        return (document.root["nodes"] as JsonArray).values.map { it as JsonObject }
    }

    fun read(document: RecipeDocument): PortraitSkinSpec? {
        val matches = nodes(document).filter { it["type"] == JsonString(TYPE) }
        require(matches.size <= 1)
        val node = matches.singleOrNull() ?: return null
        require(node.members.keys == setOf("instanceId", "type", "nodeSchema", "enabled", "params", "assets", "extensions"))
        val schema = (node["nodeSchema"] as JsonNumber).value.intValueExact()
        require(schema in LEGACY_SCHEMA..SCHEMA)
        val params = node["params"] as JsonObject
        require(
            params.members.keys == (if (schema >= 6) setOf("algorithm", "healAlgorithm", "bindings") else setOf("algorithm", "bindings")),
        )
        val expectedAlgorithm =
            if (schema ==
                13
            ) {
                ALGORITHM12
            } else if (schema ==
                12
            ) {
                ALGORITHM11
            } else if (schema ==
                11
            ) {
                ALGORITHM10
            } else if (schema ==
                10
            ) {
                ALGORITHM9
            } else if (schema ==
                9
            ) {
                ALGORITHM8
            } else if (schema ==
                8
            ) {
                ALGORITHM7
            } else if (schema ==
                7
            ) {
                ALGORITHM6
            } else if (schema ==
                6
            ) {
                ALGORITHM5
            } else if (schema ==
                5
            ) {
                ALGORITHM4
            } else if (schema == 4) {
                ALGORITHM3
            } else if (schema == 3) {
                ALGORITHM2
            } else {
                ALGORITHM
            }
        require(params["algorithm"] == JsonString(expectedAlgorithm))
        val healVersion =
            if (schema >=
                6
            ) {
                val version =
                    healAlgorithms.indexOf((params["healAlgorithm"] as JsonString).value) + 1
                require(version in 1..3)
                version
            } else if (schema ==
                5
            ) {
                3
            } else if (schema == 4) {
                2
            } else {
                1
            }
        val refs = (node["assets"] as JsonArray).values
        require(refs.size == 1)
        val ref = refs.single() as JsonObject
        require(ref.members.keys == setOf("kind", "versionId", "hash", "name") && ref["kind"] == JsonString("PORTRAIT_ANALYSIS"))
        val asset =
            PortraitAnalysisAsset(
                (ref["versionId"] as JsonString).value,
                (ref["name"] as JsonString).value,
                (ref["hash"] as JsonString).value,
            )
        val bindings =
            (params["bindings"] as JsonArray).values.map { value ->
                val binding = value as JsonObject
                val personId: String
                if (schema == LEGACY_SCHEMA) {
                    require(binding.members.keys == setOf("faceId", "skin"))
                    personId = (binding["faceId"] as JsonString).value
                } else {
                    require(binding.members.keys == setOf("personId", "faceId", "skin"))
                    personId = (binding["personId"] as JsonString).value
                }
                val faceId = (binding["faceId"] as JsonString).value
                val keys =
                    if (schema ==
                        13
                    ) {
                        parameterKeys13
                    } else if (schema ==
                        12
                    ) {
                        parameterKeys12
                    } else if (schema ==
                        11
                    ) {
                        parameterKeys11
                    } else if (schema ==
                        10
                    ) {
                        parameterKeys10
                    } else if (schema ==
                        9
                    ) {
                        parameterKeys9
                    } else if (schema ==
                        8
                    ) {
                        parameterKeys8
                    } else if (schema ==
                        7
                    ) {
                        parameterKeys7
                    } else if (schema ==
                        6
                    ) {
                        parameterKeys6
                    } else if (schema >= 4) {
                        parameterKeys4
                    } else if (schema == 3) {
                        parameterKeys3
                    } else {
                        parameterKeys
                    }
                val skin = binding["skin"] as JsonObject
                require(skin.members.keys == keys.toSet())
                val p = keys.map { (skin[it] as JsonNumber).value.toDouble() }

                fun extra(index: Int) = if (keys.size > index) p[index] else 0.0
                PortraitSkinBinding(
                    personId,
                    faceId,
                    PortraitSkinParameters(
                        p[0],
                        p[1],
                        p[2],
                        p[3],
                        p[4],
                        p[5],
                        p[6],
                        p[7],
                        p[8],
                        p[9],
                        heal = extra(10),
                        healTone = extra(11),
                        forehead = extra(12),
                        glabella = extra(13),
                        nasolabial = extra(14),
                        eyeWrinkle = extra(15),
                        darkCircle = extra(16),
                        teeth = extra(17),
                        sclera = extra(18),
                        eyeClarity = extra(19),
                    ),
                )
            }
        return PortraitSkinSpec(
            asset,
            bindings,
            (node["enabled"] as JsonBoolean).value,
            healVersion,
            if (schema >=
                9
            ) {
                4
            } else if (schema >= 8) {
                3
            } else if (schema >= 7) {
                2
            } else {
                1
            },
            if (schema >= 13) {
                4
            } else if (schema >= 12) {
                3
            } else if (schema >= 11) {
                2
            } else if (schema >= 10) {
                1
            } else {
                0
            },
        )
    }

    fun enabled(document: RecipeDocument) =
        nodes(document).firstOrNull { it["type"] == JsonString(TYPE) }?.let { (it["enabled"] as JsonBoolean).value } ?: false

    fun without(document: RecipeDocument): RecipeDocument = update(document, null)

    fun update(
        document: RecipeDocument,
        spec: PortraitSkinSpec?,
    ): RecipeDocument {
        read(document)
        val all = nodes(document)
        val old = all.firstOrNull { it["type"] == JsonString(TYPE) }
        val retained = all.filter { it !== old }
        val newNodes =
            if (spec == null) {
                retained
            } else {
                val ref = spec.asset
                val heal = spec.bindings.any { it.parameters.heal > 0.0 || it.parameters.healTone > 0.0 }
                val tone = spec.bindings.any { it.parameters.healTone > 0.0 }
                val oldSchema = old?.let { (it["nodeSchema"] as JsonNumber).value.intValueExact() }
                val useForehead =
                    spec.bindings.any {
                        it.parameters.forehead > 0.0 ||
                            it.parameters.glabella > 0.0 ||
                            it.parameters.nasolabial > 0.0 ||
                            it.parameters.eyeWrinkle > 0.0 ||
                            it.parameters.darkCircle > 0.0
                    } ||
                        (oldSchema ?: 0) >= 6
                val useGlabella =
                    (oldSchema ?: 0) >= 7 || spec.bindings.any { it.parameters.glabella > 0.0 } || (useForehead && spec.wrinkleVersion >= 2)
                val useNasolabial =
                    (oldSchema ?: 0) >= 8 ||
                        spec.bindings.any {
                            it.parameters.nasolabial > 0.0
                        } ||
                        (useForehead && spec.wrinkleVersion >= 3)
                val useEyeClarity =
                    (oldSchema ?: 0) >= 13 ||
                        spec.bindings.any {
                            it.parameters.eyeClarity > 0.0
                        } ||
                        ((oldSchema ?: 0) >= 12 && spec.detailVersion >= 4)
                val useSclera =
                    (oldSchema ?: 0) >= 12 ||
                        spec.bindings.any {
                            it.parameters.sclera > 0.0
                        } ||
                        ((oldSchema ?: 0) >= 11 && spec.detailVersion >= 3) ||
                        useEyeClarity
                val useTeeth =
                    (oldSchema ?: 0) >= 11 ||
                        spec.bindings.any {
                            it.parameters.teeth > 0.0
                        } ||
                        ((oldSchema ?: 0) >= 10 && spec.detailVersion >= 2) ||
                        useSclera
                val useDarkCircle =
                    (oldSchema ?: 0) >= 10 ||
                        spec.bindings.any {
                            it.parameters.darkCircle > 0.0
                        } ||
                        (useNasolabial && spec.detailVersion >= 1) ||
                        useTeeth
                val useEye =
                    (oldSchema ?: 0) >= 9 ||
                        spec.bindings.any {
                            it.parameters.eyeWrinkle > 0.0
                        } ||
                        (useNasolabial && spec.wrinkleVersion >= 4) ||
                        useDarkCircle
                val useCorrected = (heal || (oldSchema ?: 0) >= 3) && spec.autoHealVersion == 3
                val useTone = tone || (oldSchema ?: 0) >= 4
                val useHeal = heal || (oldSchema ?: 0) >= 3
                val keys =
                    if (useEyeClarity) {
                        parameterKeys13
                    } else if (useSclera) {
                        parameterKeys12
                    } else if (useTeeth) {
                        parameterKeys11
                    } else if (useDarkCircle) {
                        parameterKeys10
                    } else if (useEye) {
                        parameterKeys9
                    } else if (useNasolabial) {
                        parameterKeys8
                    } else if (useGlabella) {
                        parameterKeys7
                    } else if (useForehead) {
                        parameterKeys6
                    } else if (useCorrected ||
                        useTone
                    ) {
                        parameterKeys4
                    } else if (useHeal) {
                        parameterKeys3
                    } else {
                        parameterKeys
                    }
                val nodeSchema =
                    if (useEyeClarity) {
                        13
                    } else if (useSclera) {
                        12
                    } else if (useTeeth) {
                        11
                    } else if (useDarkCircle) {
                        10
                    } else if (useEye) {
                        9
                    } else if (useNasolabial) {
                        8
                    } else if (useGlabella) {
                        7
                    } else if (useForehead) {
                        6
                    } else if (useCorrected) {
                        5
                    } else if (useTone) {
                        4
                    } else if (useHeal) {
                        3
                    } else {
                        2
                    }
                val algorithm =
                    if (useEyeClarity) {
                        ALGORITHM12
                    } else if (useSclera) {
                        ALGORITHM11
                    } else if (useTeeth) {
                        ALGORITHM10
                    } else if (useDarkCircle) {
                        ALGORITHM9
                    } else if (useEye) {
                        ALGORITHM8
                    } else if (useNasolabial) {
                        ALGORITHM7
                    } else if (useGlabella) {
                        ALGORITHM6
                    } else if (useForehead) {
                        ALGORITHM5
                    } else if (useCorrected) {
                        ALGORITHM4
                    } else if (useTone) {
                        ALGORITHM3
                    } else if (useHeal) {
                        ALGORITHM2
                    } else {
                        ALGORITHM
                    }
                val bindings =
                    spec.bindings.sortedBy { it.faceId }.map { binding ->
                        val values =
                            binding.parameters.toNative() +
                                listOf(
                                    binding.parameters.heal,
                                    binding.parameters.healTone,
                                    binding.parameters.forehead,
                                    binding.parameters.glabella,
                                    binding.parameters.nasolabial,
                                    binding.parameters.eyeWrinkle,
                                    binding.parameters.darkCircle,
                                    binding.parameters.teeth,
                                    binding.parameters.sclera,
                                    binding.parameters.eyeClarity,
                                )
                        JsonObject(
                            mapOf(
                                "personId" to JsonString(binding.personId),
                                "faceId" to JsonString(binding.faceId),
                                "skin" to JsonObject(keys.mapIndexed { i, k -> k to JsonNumber(values[i].toString()) }.toMap()),
                            ),
                        )
                    }
                retained +
                    JsonObject(
                        mapOf(
                            "instanceId" to (old?.get("instanceId") ?: JsonString(UUID.randomUUID().toString())),
                            "type" to JsonString(TYPE),
                            "nodeSchema" to JsonNumber(nodeSchema.toString()),
                            "enabled" to JsonBoolean(spec.enabled),
                            "extensions" to (old?.get("extensions") ?: JsonObject(emptyMap())),
                            "params" to
                                JsonObject(
                                    mapOf("algorithm" to JsonString(algorithm), "bindings" to JsonArray(bindings)) +
                                        (
                                            if (useForehead) {
                                                mapOf(
                                                    "healAlgorithm" to JsonString(healAlgorithms[spec.autoHealVersion - 1]),
                                                )
                                            } else {
                                                emptyMap()
                                            }
                                        ),
                                ),
                            "assets" to
                                JsonArray(
                                    listOf(
                                        JsonObject(
                                            mapOf(
                                                "kind" to JsonString("PORTRAIT_ANALYSIS"),
                                                "versionId" to JsonString(ref.versionId),
                                                "hash" to JsonString(ref.hash),
                                                "name" to JsonString(ref.name),
                                            ),
                                        ),
                                    ),
                                ),
                        ),
                    )
            }
        return RecipeDocument.parse(JsonObject(document.root.members + ("nodes" to JsonArray(newNodes))).canonical())
    }
}
