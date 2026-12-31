plugins { id("com.android.library") }

android {
    namespace = "com.photobridge.engine.analysis"
    compileSdk = 37
    defaultConfig {
        consumerProguardFiles("consumer-proguard-rules.pro")
        minSdk = 28 }
    androidResources { noCompress += listOf("tflite", "task") }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
}

dependencies {
    api(project(":pb-core-model"))
    api(project(":pb-render-api"))
    implementation("com.google.mediapipe:tasks-vision:1.1.1")
    implementation("androidx.annotation:annotation:1.9.1")
}
