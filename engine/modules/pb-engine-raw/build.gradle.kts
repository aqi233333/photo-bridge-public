plugins { id("com.android.library") }

android {
    namespace = "com.photobridge.engine.raw"
    compileSdk = 37
    ndkVersion = "29.0.14206865"
    defaultConfig {
        consumerProguardFiles("consumer-proguard-rules.pro")
        minSdk = 28
        ndk { abiFilters += listOf("arm64-v8a", "x86_64") }
    }
    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
}

dependencies {
    api(project(":pb-core-model"))
    api(project(":pb-render-api"))
    api(project(":pb-engine-jpeg"))
}
