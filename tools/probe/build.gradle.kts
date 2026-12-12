plugins {
    alias(libs.plugins.player.android.application)
    alias(libs.plugins.player.android.compose)
}

android {
    namespace = "com.sammykins.player.probe"
    defaultConfig { applicationId = "com.sammykins.player.probe" }
}

dependencies {
    implementation(projects.core.plex)
    implementation(projects.core.playback)
    implementation(projects.core.downloads)
    implementation(libs.androidx.activity.compose)
}
