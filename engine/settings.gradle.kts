pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "photo-bridge-engine"

include(":pb-core-model")
project(":pb-core-model").projectDir = file("modules/pb-core-model")

include(":pb-render-api")
project(":pb-render-api").projectDir = file("modules/pb-render-api")

include(":pb-editor-session")
project(":pb-editor-session").projectDir = file("modules/pb-editor-session")

include(":pb-engine-color")
project(":pb-engine-color").projectDir = file("modules/pb-engine-color")

include(":pb-engine-jpeg")
project(":pb-engine-jpeg").projectDir = file("modules/pb-engine-jpeg")

include(":pb-engine-raw")
project(":pb-engine-raw").projectDir = file("modules/pb-engine-raw")

include(":pb-engine-analysis")
project(":pb-engine-analysis").projectDir = file("modules/pb-engine-analysis")

include(":pb-export-codec")
project(":pb-export-codec").projectDir = file("modules/pb-export-codec")

include(":pb-render-plan")
project(":pb-render-plan").projectDir = file("modules/pb-render-plan")

include(":pb-engine-gpu")
project(":pb-engine-gpu").projectDir = file("modules/pb-engine-gpu")

include(":pb-camera-ptp")
project(":pb-camera-ptp").projectDir = file("modules/pb-camera-ptp")

include(":pb-engine-stitch")
project(":pb-engine-stitch").projectDir = file("modules/pb-engine-stitch")
