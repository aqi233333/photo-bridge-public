import com.android.build.api.instrumentation.AsmClassVisitorFactory
import com.android.build.api.instrumentation.ClassContext
import com.android.build.api.instrumentation.ClassData
import com.android.build.api.instrumentation.InstrumentationParameters
import com.android.build.api.instrumentation.InstrumentationScope
import org.objectweb.asm.ClassVisitor
import org.objectweb.asm.MethodVisitor
import org.objectweb.asm.Opcodes
import java.io.File
import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose") version "2.2.20"
}

val signingDir = (project.findProperty("pbSigningDir") as String?)
    ?.takeIf { it.isNotBlank() }
    ?.let { file(it) }
    ?: rootProject.file("signing")
val signingPropertiesFile = signingDir.resolve("release.properties")
val signingProperties = Properties().apply {
    if (signingPropertiesFile.isFile) signingPropertiesFile.inputStream().use { load(it) }
}
fun signingFile(path: String): File {
    val direct = File(path)
    if (direct.isAbsolute) return direct
    val candidates = listOf(
        signingDir.resolve(path),
        signingDir.parentFile?.resolve(path),
        rootProject.file(path),
    )
    return candidates.filterNotNull().firstOrNull { it.isFile } ?: signingDir.resolve(path)
}
fun javaString(value: String): String =
    "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\""

val diagnosticUploadUrl = (project.findProperty("pbDiagnosticUploadUrl") as String?)?.trim().orEmpty()
val pbVersionCode = (project.findProperty("pbVersionCode") as String?)?.toIntOrNull() ?: 100
val pbVersionName = (project.findProperty("pbVersionName") as String?) ?: "1.0.0"

android {
    namespace = "com.photobridge.app"
    compileSdk = 37
    ndkVersion = "29.0.14206865"

    defaultConfig {
        applicationId = "com.photobridge.app"
        minSdk = 28
        targetSdk = 37
        versionCode = pbVersionCode
        versionName = pbVersionName
        buildConfigField("String", "DIAGNOSTIC_UPLOAD_URL", javaString(diagnosticUploadUrl))
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    signingConfigs {
        if (signingPropertiesFile.isFile) {
            create("release") {
                storeFile = signingFile(signingProperties.getProperty("storeFile"))
                storePassword = signingProperties.getProperty("storePassword")
                keyAlias = signingProperties.getProperty("keyAlias")
                keyPassword = signingProperties.getProperty("keyPassword")
                storeType = signingProperties.getProperty("storeType", "PKCS12")
            }
        }
    }

    buildTypes {
        release {
            if (signingPropertiesFile.isFile) {
                signingConfig = signingConfigs.getByName("release")
            } else if ((project.findProperty("pbReleaseDebugSigning") as String?)?.toBoolean() == true) {
                signingConfig = signingConfigs.getByName("debug")
            }
            ndk {
                abiFilters.add("arm64-v8a")
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }
}

dependencies {
    implementation("com.photobridge:pb-core-model")
    implementation("com.photobridge:pb-render-api")
    implementation("com.photobridge:pb-render-plan")
    implementation("com.photobridge:pb-editor-session")
    implementation("com.photobridge:pb-engine-jpeg")
    implementation("com.photobridge:pb-engine-raw")
    implementation("com.photobridge:pb-engine-gpu")
    implementation("com.photobridge:pb-engine-stitch")
    implementation("com.photobridge:pb-engine-analysis")
    implementation("com.photobridge:pb-export-codec")
    implementation("com.photobridge:pb-camera-ptp")
    implementation("androidx.exifinterface:exifinterface:1.4.1")

    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("androidx.compose.ui:ui:1.12.0")
    implementation("androidx.compose.ui:ui-graphics:1.12.0")
    implementation("androidx.compose.foundation:foundation:1.12.0")
    implementation("androidx.compose.material3:material3:1.5.0")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}

abstract class LocalTaskStats : AsmClassVisitorFactory<InstrumentationParameters.None> {
    override fun isInstrumentable(classData: ClassData) =
        classData.className == "com.google.mediapipe.tasks.core.logging.TasksStatsLoggerFactory"

    override fun createClassVisitor(classContext: ClassContext, nextClassVisitor: ClassVisitor): ClassVisitor =
        object : ClassVisitor(Opcodes.ASM9, nextClassVisitor) {
            private var replaced = false
            override fun visitMethod(access: Int, name: String, descriptor: String, signature: String?,
                                     exceptions: Array<out String>?): MethodVisitor {
                val delegate = super.visitMethod(access, name, descriptor, signature, exceptions)
                if (name != "create") return delegate
                return object : MethodVisitor(Opcodes.ASM9, delegate) {
                    override fun visitMethodInsn(opcode: Int, owner: String, method: String, desc: String, isInterface: Boolean) {
                        val prefix = "com/google/mediapipe/tasks/core/logging/"
                        if (opcode == Opcodes.INVOKESTATIC && owner == prefix + "TasksStatsProtoLogger" && method == "create") {
                            val dummy = prefix + "TasksStatsDummyLogger"
                            super.visitMethodInsn(opcode, dummy, method, desc.substringBefore(')') + ")L$dummy;", false)
                            replaced = true
                        } else super.visitMethodInsn(opcode, owner, method, desc, isInterface)
                    }
                }
            }
            override fun visitEnd() {
                check(replaced) { "MediaPipe statistics factory changed. Verify the local logger integration." }
                super.visitEnd()
            }
        }
}

androidComponents.onVariants { variant ->
    variant.instrumentation.transformClassesWith(LocalTaskStats::class.java, InstrumentationScope.ALL) {}
}
