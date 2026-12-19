plugins {
    alias(libs.plugins.player.android.application)
    alias(libs.plugins.player.android.compose)
    alias(libs.plugins.meta.spatial)
}

spatial {
    shaders { sources.add(project.layout.projectDirectory.dir("spatial/shaders")) }
}

android {
    namespace = "com.sammykins.quest"
    ndkVersion = "27.0.12077973"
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
        baselineProfiles.directories += "../app/src/shared/baselineProfiles"
    }
}

dependencies {
    implementation(platform(libs.metavrx.bom))
    implementation(libs.metavrx.layout)
    implementation(libs.metavrx.windows)
    implementation(libs.metavrx.ui)
    implementation(libs.spatial.toolkit)
    implementation(libs.spatial.vr)
    implementation(libs.spatial.mruk)
    implementation(libs.spatial.audio)
    implementation(libs.spatial.compose)
    implementation(projects.core.designsystem)
    implementation(projects.core.diagnostics)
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
