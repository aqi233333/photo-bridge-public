package com.photobridge.core.plan

import com.photobridge.core.model.AffineGeometry
import com.photobridge.core.model.FrameGeometry
import com.photobridge.core.model.GeometryChain
import com.photobridge.core.model.GeometryFrame
import com.photobridge.core.model.GeometryIdentity
import com.photobridge.core.model.GeometrySpace
import com.photobridge.core.model.PipelineLimits
import com.photobridge.core.model.RasterWarpField
import com.photobridge.core.model.ViewportSpec
import com.photobridge.core.render.RenderRequest
import java.io.File

object FrameGeometryBuilder {
    fun build(
        request: RenderRequest,
        geometry: ViewportGeometry,
        width: Int,
        height: Int,
        viewport: ViewportSpec,
        grid: RasterWarpField?,
        sourceGeometry: (File, GeometryFrame, GeometryIdentity) -> AffineGeometry?,
    ): FrameGeometry? {
        if (geometry.sourceWidth !in 1..PipelineLimits.MAX_DIMENSION ||
            geometry.sourceHeight !in 1..PipelineLimits.MAX_DIMENSION ||
            width !in 1..PipelineLimits.MAX_DIMENSION ||
            height !in 1..PipelineLimits.MAX_DIMENSION ||
            request.sourceRevision.length > 4096
        ) {
            return null
        }
        val identity =
            GeometryIdentity(
                request.sourceRevision,
                grid?.identity?.analysisHash ?: GeometryIdentity.NO_ANALYSIS_HASH,
                "frame-boundary-v1:${request.recipe.hash}",
            )
        val base = GeometryFrame(GeometrySpace.BASE, geometry.sourceWidth, geometry.sourceHeight)
        val edit = base.copy(space = GeometrySpace.EDIT)
        val view = AffineGeometry.viewport(edit, viewport, identity)
        val output = GeometryFrame(GeometrySpace.OUTPUT, width, height)
        val tail = AffineGeometry.output(view.to, width, height, identity)
        val chain =
            GeometryChain(
                listOf(
                    grid ?: AffineGeometry(base, edit, identity, 1.0, 0.0, 0.0, 1.0, 0.0, 0.0),
                    view,
                    tail,
                ),
                identity,
            )
        return FrameGeometry(
            identity,
            base,
            output,
            chain,
            sourceGeometry(request.source, base, identity),
        )
    }
}
