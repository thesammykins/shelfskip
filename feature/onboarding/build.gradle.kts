plugins {
    alias(libs.plugins.player.android.library)
    alias(libs.plugins.player.android.compose)
}

dependencies {
    api(projects.core.plex)
    api(projects.core.jellyfin)
    implementation(projects.core.designsystem)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.compose.foundation)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.kotlinx.coroutines.android)
}
