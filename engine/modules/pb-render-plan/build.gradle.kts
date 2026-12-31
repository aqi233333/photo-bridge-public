plugins { id("com.android.library") }

android {
    namespace = "com.photobridge.core.plan"
    compileSdk = 37
    defaultConfig { minSdk = 28 }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
    testOptions { unitTests.isReturnDefaultValues = true }
}

dependencies {
    api(project(":pb-core-model"))
    api(project(":pb-render-api"))
    testImplementation("junit:junit:4.13.2")
}
