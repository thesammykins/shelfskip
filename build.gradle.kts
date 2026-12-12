plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.android.lint) apply false
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.kotlin.serialization) apply false
    alias(libs.plugins.ksp) apply false
    alias(libs.plugins.spotless)
}

// Formatting is checked once, from the root, across every module and build-logic.
spotless {
    kotlin {
        target("**/*.kt")
        targetExclude("**/build/**")
        ktlint(libs.versions.ktlint.get())
            .customRuleSets(
                listOf(
                    libs.composeRules.ktlint
                        .get()
                        .toString(),
                ),
            )
    }
    kotlinGradle {
        target("**/*.gradle.kts")
        targetExclude("**/build/**")
        ktlint(libs.versions.ktlint.get())
    }
}

// `./gradlew verify` runs this and every module's own `verify` task.
tasks.register("verify") {
    group = "verification"
    description = "Checks formatting across the repository."
    dependsOn("spotlessCheck")
}

tasks.register<Exec>("checkBoxPerformance") {
    group = "verification"
    description = "Compares the installed Pocket TV Pro release with its performance budgets."
    dependsOn(":app:assembleRelease")
    commandLine("python3", "tools/performance/box.py")
}
