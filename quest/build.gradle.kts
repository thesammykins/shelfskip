plugins {
    alias(libs.plugins.player.android.application)
    alias(libs.plugins.player.android.compose)
}

android {
    namespace = "com.sammykins.quest"
    defaultConfig {
        applicationId = "com.sammykins.shelfskip.quest"
        minSdk = 34
        // Only the TV box needs the convention plugin's 32-bit decoders.
        ndk.abiFilters.remove("armeabi-v7a")
    }
    providers.gradleProperty("mainBuild").orNull?.let { build ->
        defaultConfig {
            versionCode = build.toInt()
            versionName = "0.1.$build"
        }
        buildTypes.getByName("release").signingConfig = null
    }
    sourceSets.getByName("main") {
        kotlin.directories += "spatial/src/main/kotlin"
        // Share the download job host and viewer storage, without the TV launcher integration.
        kotlin.directories += "../app/src/shared/kotlin"
        res.directories += "../app/src/shared/res"
    }
}

dependencies {
    implementation(projects.core.designsystem)
    implementation(projects.core.downloads)
    implementation(projects.core.plex)
    implementation(projects.core.playback)
    implementation(projects.feature.onboarding)
    implementation(projects.feature.home)
    implementation(projects.feature.downloads)
    implementation(projects.feature.settings)
    implementation(projects.feature.details)
    implementation(projects.feature.player)
    implementation(projects.feature.library)
    implementation(projects.feature.search)
    implementation(projects.feature.collection)
    implementation(projects.feature.person)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.compose.foundation)
    implementation(libs.androidx.navigation3.runtime)
    implementation(libs.androidx.navigation3.ui)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.viewmodel.navigation3)
    implementation(libs.coil.compose)
    implementation(libs.coil.network.okhttp)
}
