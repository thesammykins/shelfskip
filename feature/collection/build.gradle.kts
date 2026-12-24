plugins {
    alias(libs.plugins.player.android.library)
    alias(libs.plugins.player.android.compose)
}

dependencies {
    implementation(projects.core.designsystem)
    implementation(projects.core.downloads)
    implementation(projects.core.jellyfin)
    implementation(projects.core.plex)
    implementation(libs.androidx.compose.foundation)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.kotlinx.coroutines.android)
}
