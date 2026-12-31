package com.photobridge.engine.raw

import android.graphics.Bitmap
import com.photobridge.core.model.CubeLut
import com.photobridge.core.model.JsonObject
import com.photobridge.core.model.PipelineLimits
import com.photobridge.core.model.RawDevelopCodec
import com.photobridge.core.model.RecipeDocument
import com.photobridge.core.model.SourceSignatures
import com.photobridge.core.model.dcp.DcpProfile
import com.photobridge.core.render.RenderLimit
import com.photobridge.core.render.RenderResourceLimit
import com.photobridge.engine.jpeg.JpegBackend
import java.io.File

class RawBackend(
    budgetBytes: Long = minOf(256L * 1024 * 1024, Runtime.getRuntime().maxMemory() / 2),
    private val nativeBudget: Long = 768L * 1024 * 1024,
    private val resolveDcp: ((String, String) -> DcpProfile)? = null,
    resolveLut: ((String, String) -> CubeLut)? = null,
    processors: List<com.photobridge.core.render.EffectProcessor> = emptyList(),
) : JpegBackend(budgetBytes, resolveLut, processors) {
    override val profileId =
        super.profileId + ";libraw-0.21.4-ahd-as-shot-linear16-area-srgb-v1;raw-develop-ev-wb-fbdd-v1;dcp-photobridge-hsd-mix-v1"

    override fun effectDocument(recipe: RecipeDocument) = RawDevelopCodec.forPostDevelopStages(recipe)

    override fun sourceGeometry(
        source: File,
        base: com.photobridge.core.model.GeometryFrame,
        identity: com.photobridge.core.model.GeometryIdentity,
    ): com.photobridge.core.model.AffineGeometry? =
        if (SourceSignatures.rasterMime(source) != null) super.sourceGeometry(source, base, identity) else null

    public override fun decodeSource(
        source: File,
        recipe: RecipeDocument,
        target: (Int, Int) -> Pair<Int, Int>,
        isCurrent: () -> Boolean,
        resources: RenderResourceLimit,
    ): Bitmap {
        val raw = (recipe.root["develop"] as? JsonObject)?.get("raw")
        if (SourceSignatures.rasterMime(source) != null) {
            if (raw != null) throw RenderLimit("RECIPE_UNSUPPORTED", "RAW development cannot be applied to JPEG/PNG")
            return super.decodeSource(source, recipe, target, isCurrent, resources)
        }
        return NativeRaw.renderRecipe(
            source,
            recipe.schema,
            raw?.canonical(),
            minOf(nativeBudget, resources.maxWorkingBytes),
            minOf(PipelineLimits.MAX_PIXELS, resources.maxPixels),
            target,
            resolveDcp,
            isCurrent,
        )
    }
}
