pluginManagement {
    repositories {
        maven { url = uri("https://maven.aliyun.com/repository/google") }
        maven { url = uri("https://maven.aliyun.com/repository/gradle-plugin") }
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositories {
        maven { url = uri("https://maven.aliyun.com/repository/google") }
        google()
        mavenCentral()
    }
}

rootProject.name = "photo-bridge"

include(":app")

includeBuild("engine") {
    dependencySubstitution {
        listOf(
            "pb-core-model",
            "pb-render-api",
            "pb-editor-session",
            "pb-engine-color",
            "pb-engine-jpeg",
            "pb-engine-raw",
            "pb-engine-analysis",
            "pb-export-codec",
            "pb-render-plan",
            "pb-engine-gpu",
            "pb-engine-stitch",
            "pb-camera-ptp",
        ).forEach { name ->
            substitute(module("com.photobridge:$name")).using(project(":$name"))
        }
    }
}
