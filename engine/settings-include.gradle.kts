val pipelineDir = "engine"

listOf(
    ":pb-core-model",
    ":pb-render-api",
    ":pb-editor-session",
    ":pb-engine-color",
    ":pb-engine-jpeg",
    ":pb-engine-raw",
    ":pb-engine-analysis",
    ":pb-export-codec",
    ":pb-render-plan",
    ":pb-engine-gpu",
    ":pb-engine-stitch",
    ":pb-camera-ptp",
).forEach { path ->
    include(path)
    project(path).projectDir = file("$pipelineDir/modules/${path.substring(1)}")
}
