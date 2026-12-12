package com.sammykins.player.buildlogic

import com.android.build.api.dsl.Lint
import org.gradle.api.JavaVersion
import org.gradle.api.Project
import org.gradle.api.artifacts.VersionCatalog
import org.gradle.api.artifacts.VersionCatalogsExtension
import org.gradle.kotlin.dsl.getByType

// Compose 1.13 needs compile SDK 37.1 or newer.
internal const val COMPILE_SDK = 37
internal const val COMPILE_SDK_MINOR = 2
internal const val TARGET_SDK = 37
internal const val MIN_SDK = 29
internal val JAVA_VERSION = JavaVersion.VERSION_17

internal val Project.libs: VersionCatalog
    get() = extensions.getByType<VersionCatalogsExtension>().named("libs")

/** `:core:model` becomes `com.sammykins.player.core.model`. */
internal val Project.moduleNamespace: String
    get() = "com.sammykins.player" + path.replace(':', '.')

/** Every lint warning fails the build, except checks whose result changes with the date. */
internal fun Lint.configureLint() {
    warningsAsErrors = true
    abortOnError = true
    checkDependencies = false
    disable +=
        setOf(
            "AndroidGradlePluginVersion",
            "GradleDependency",
            "NewerVersionAvailable",
            "OldTargetApi",
        )
}

/** The module's part of `./gradlew verify`: compile, lint and module boundaries. */
internal fun Project.registerVerify(vararg checks: String) {
    registerModuleBoundaryCheck()
    tasks.register("verify") {
        group = "verification"
        description = "Compiles this module, lints it and checks its module boundaries."
        dependsOn(*checks, "checkModuleBoundaries")
    }
}
