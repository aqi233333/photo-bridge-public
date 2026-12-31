plugins { id("com.android.library") }

android {
    namespace = "com.photobridge.engine.jpeg"
    compileSdk = 37
    defaultConfig {
        minSdk = 28
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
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
    implementation(project(":pb-engine-color"))
    implementation(project(":pb-render-plan"))
    implementation("androidx.exifinterface:exifinterface:1.4.1")
    implementation("androidx.annotation:annotation:1.9.1")
    testImplementation("junit:junit:4.13.2")
    androidTestImplementation("androidx.test:runner:1.5.2")
    androidTestImplementation("androidx.test.ext:junit:1.1.5")
}
