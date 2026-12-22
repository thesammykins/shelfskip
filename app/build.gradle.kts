plugins {
    alias(libs.plugins.player.android.application)
    alias(libs.plugins.player.android.compose)
}

android {
    sourceSets.getByName("main") {
        kotlin.directories += "src/shared/kotlin"
        res.directories += "src/shared/res"
        baselineProfiles.directories += "src/shared/baselineProfiles"
    }
    // Ship both ABIs compressed. Android extracts only the device's ABI at install time.
    packaging.jniLibs.useLegacyPackaging = true
    providers.gradleProperty("mainBuild").orNull?.let { build ->
        defaultConfig {
            versionCode = build.toInt()
            versionName = "0.1.$build"
        }
        // The publisher signs the aligned APK outside Gradle with the private release key.
        buildTypes.getByName("release").signingConfig = null
    }
}

dependencies {
    implementation(projects.core.designsystem)
    implementation(projects.core.diagnostics)
    implementation(projects.core.downloads)
    implementation(projects.core.plex)
    implementation(projects.core.playback)
    implementation(projects.core.tvhome)
    implementation(projects.feature.onboarding)
    implementation(projects.feature.home)
    implementation(projects.feature.downloads)
    implementation(projects.feature.settings)
    implementation(projects.feature.details)
    implementation(projects.feature.player)
    implementation(projects.feature.library)
    implementation(projects.feature.livetv)
    implementation(projects.feature.search)
    implementation(projects.feature.collection)
    implementation(projects.feature.person)
    implementation(libs.google.cast)
    implementation(libs.airkast.android)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.navigation3.runtime)
    implementation(libs.androidx.navigation3.ui)
    implementation(libs.androidx.lifecycle.viewmodel.navigation3)
    implementation(libs.coil.compose)
    implementation(libs.coil.network.okhttp)
}
