plugins {
    alias(libs.plugins.player.android.library)
    alias(libs.plugins.player.android.compose)
}

dependencies {
    implementation(libs.coil.compose)
    implementation(projects.core.designsystem)
    implementation(projects.core.plex)
    implementation(projects.core.playback)
    implementation(projects.core.downloads)
    implementation(projects.core.jellyfin)
    implementation(libs.androidx.compose.foundation)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
}
