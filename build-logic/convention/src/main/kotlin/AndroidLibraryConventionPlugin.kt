import com.android.build.api.dsl.LibraryExtension
import com.sammykins.player.buildlogic.COMPILE_SDK
import com.sammykins.player.buildlogic.COMPILE_SDK_MINOR
import com.sammykins.player.buildlogic.JAVA_VERSION
import com.sammykins.player.buildlogic.MIN_SDK
import com.sammykins.player.buildlogic.configureLint
import com.sammykins.player.buildlogic.moduleNamespace
import com.sammykins.player.buildlogic.registerVerify
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.kotlin.dsl.configure

class AndroidLibraryConventionPlugin : Plugin<Project> {
    override fun apply(target: Project) =
        with(target) {
            pluginManager.apply("com.android.library")
            extensions.configure<LibraryExtension> {
                namespace = moduleNamespace
                compileSdk { version = release(COMPILE_SDK) { minorApiLevel = COMPILE_SDK_MINOR } }
                defaultConfig { minSdk = MIN_SDK }
                compileOptions {
                    sourceCompatibility = JAVA_VERSION
                    targetCompatibility = JAVA_VERSION
                }
                lint { configureLint() }
            }
            registerVerify("assembleDebug", "lintDebug")
        }
}
