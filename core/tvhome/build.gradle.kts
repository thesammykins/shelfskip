plugins {
    alias(libs.plugins.player.android.library)
}

dependencies {
    implementation(projects.core.plex)
    implementation(libs.androidx.tvprovider)
}
