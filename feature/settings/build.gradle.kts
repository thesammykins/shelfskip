plugins {
    alias(libs.plugins.player.android.library)
    alias(libs.plugins.player.android.compose)
}

dependencies {
    implementation(projects.core.designsystem)
    implementation(projects.core.diagnostics)
    implementation(projects.core.playback)
    implementation(projects.core.model)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.compose.foundation)
    implementation(libs.androidx.datastore.preferences)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.kotlinx.coroutines.android)
}
