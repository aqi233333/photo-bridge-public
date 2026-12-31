plugins { id("com.android.library") }

android {
    namespace = "com.photobridge.core.editor"
    compileSdk = 37
    defaultConfig { minSdk = 28 }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
}

dependencies {
    api(project(":pb-core-model"))
    testImplementation("junit:junit:4.13.2")
}
