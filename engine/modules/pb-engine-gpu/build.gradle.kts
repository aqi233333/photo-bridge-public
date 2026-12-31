plugins { id("com.android.library") }

android {
    namespace = "com.photobridge.engine.gpu"
    compileSdk = 37
    ndkVersion = "29.0.14206865"
    defaultConfig {
        minSdk = 28
        consumerProguardFiles("consumer-proguard-rules.pro")
        ndk { abiFilters += listOf("arm64-v8a", "x86_64") }
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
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
    testOptions { unitTests.isReturnDefaultValues = true }
}

dependencies {
    api(project(":pb-core-model"))
    api(project(":pb-render-api"))
    implementation(project(":pb-render-plan"))
    implementation(project(":pb-engine-raw"))
    implementation(project(":pb-engine-color"))
    implementation("androidx.exifinterface:exifinterface:1.4.1")
    testImplementation("junit:junit:4.13.2")
    androidTestImplementation(project(":pb-engine-jpeg"))
    androidTestImplementation(project(":pb-export-codec"))
    androidTestImplementation("androidx.test:runner:1.5.2")
    androidTestImplementation("androidx.test.ext:junit:1.1.5")
}
