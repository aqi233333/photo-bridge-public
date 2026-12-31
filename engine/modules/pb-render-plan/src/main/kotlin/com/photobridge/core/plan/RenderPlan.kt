package com.photobridge.core.plan

import com.photobridge.core.model.FaceMesh
import com.photobridge.core.model.GeometryFrame
import com.photobridge.core.model.LutInstance
import com.photobridge.core.model.PortraitAnalysisData
import com.photobridge.core.model.PortraitSkinParameters
import com.photobridge.core.model.RasterWarpField
import com.photobridge.core.model.ToneParameters
import com.photobridge.core.model.ViewportSpec
import com.photobridge.core.render.RenderRequest

data class RenderPlan(
    val request: RenderRequest,
    val tone: ToneParameters,
    val luts: List<LutInstance>,
    val viewport: ViewportSpec,
    val geometry: ViewportGeometry,
    val portrait: PortraitPlan?,
    val warp: WarpPlan?,
    val planHash: String,
)

data class ViewportGeometry(
    val sourceWidth: Int,
    val sourceHeight: Int,
    val decodeWidth: Int,
    val decodeHeight: Int,
    val width: Int,
    val height: Int,
)

data class PortraitPlan(
    val data: PortraitAnalysisData,
    val skinEnabled: Boolean,
    val autoHealVersion: Int,
    val wrinkleVersion: Int,
    val detailVersion: Int,
    val faces: List<PortraitFacePlan>,
)

data class PortraitFacePlan(
    val faceId: String,
    val mesh: FaceMesh,
    val parameters: PortraitSkinParameters,
    val effects: PortraitEffects,
)

data class PortraitEffects(
    val skin: Boolean,
    val heal: Boolean,
    val forehead: Boolean,
    val glabella: Boolean,
    val nasolabial: Boolean,
    val eyeWrinkle: Boolean,
    val darkCircle: Boolean,
    val teeth: Boolean,
    val sclera: Boolean,
    val eyeClarity: Boolean,
)

data class WarpPlan(
    val grid: RasterWarpField,
    val pipelineProfile: String,
    val from: GeometryFrame,
    val to: GeometryFrame,
)
