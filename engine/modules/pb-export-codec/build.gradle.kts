plugins { id("com.android.library") }

android {
    namespace = "com.photobridge.data.export"
    compileSdk = 37
    defaultConfig { minSdk = 28 }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
}

dependencies {
    api(project(":pb-core-model"))
    api(project(":pb-render-api"))
    implementation("androidx.exifinterface:exifinterface:1.4.1")
    implementation("androidx.annotation:annotation:1.9.1")
}
