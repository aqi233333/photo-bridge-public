plugins { id("com.android.library") }

android {
    namespace = "com.photobridge.core.render"
    compileSdk = 37
    defaultConfig { minSdk = 28 }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
}

dependencies {
    api(project(":pb-core-model"))
}
