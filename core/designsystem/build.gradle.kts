plugins {
    alias(libs.plugins.player.android.library)
    alias(libs.plugins.player.android.compose)
}

android {
    sourceSets.getByName("main").res.directories += "../../assets/cue/res"
}

dependencies {
    implementation(projects.core.model)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.compose.foundation)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.tv.material)
    implementation(libs.materialkolor)
    implementation(libs.haze)
    implementation(libs.coil.compose)
    implementation(libs.coil.network.okhttp)
    implementation(libs.androidx.window)
    implementation(libs.zxing.core)
}
