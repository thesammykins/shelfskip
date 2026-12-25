import com.android.build.api.dsl.ApplicationExtension
import com.sammykins.player.buildlogic.COMPILE_SDK
import com.sammykins.player.buildlogic.COMPILE_SDK_MINOR
import com.sammykins.player.buildlogic.JAVA_VERSION
import com.sammykins.player.buildlogic.MIN_SDK
import com.sammykins.player.buildlogic.TARGET_SDK
import com.sammykins.player.buildlogic.configureLint
import com.sammykins.player.buildlogic.registerVerify
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.kotlin.dsl.configure

class AndroidApplicationConventionPlugin : Plugin<Project> {
    override fun apply(target: Project) =
        with(target) {
            pluginManager.apply("com.android.application")
            val build = providers.gradleProperty("mainBuild").orNull
            extensions.configure<ApplicationExtension> {
                namespace = "com.sammykins.player"
                compileSdk { version = release(COMPILE_SDK) { minorApiLevel = COMPILE_SDK_MINOR } }
                defaultConfig {
                    applicationId = "com.sammykins.player"
                    minSdk = MIN_SDK
                    targetSdk = TARGET_SDK
                    versionCode = build?.toInt() ?: 1
                    versionName = listOfNotNull("0.1", build).joinToString(".")
                    // The Pocket TV Pro's chip family ships Android with a 32-bit userspace.
                    ndk { abiFilters += listOf("armeabi-v7a", "arm64-v8a") }
                }
                buildTypes {
                    // Debug Compose is many times slower on the box, so the box runs this: shrunk and
                    // optimised, not debuggable, and signed with the committed debug key so it installs
                    // over a debug build without touching downloads.
                    getByName("release") {
                        isMinifyEnabled = true
                        isShrinkResources = true
                        proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
                        // The publisher signs a main build outside Gradle with the private release key.
                        if (build == null) signingConfig = signingConfigs.getByName("debug")
                    }
                }
                compileOptions {
                    sourceCompatibility = JAVA_VERSION
                    targetCompatibility = JAVA_VERSION
                }
                lint { configureLint() }
            }
            registerVerify("assembleDebug", "lintDebug")
        }
}
