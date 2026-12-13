plugins {
    alias(libs.plugins.player.jvm.library)
    alias(libs.plugins.kotlin.serialization)
}

lint {
    // This check applies only to Android API 18 and older. The app starts at API 29.
    disable += "TrulyRandom"
}

dependencies {
    api(projects.core.plex)
    implementation(libs.okhttp.tls)
    implementation(libs.kotlinx.serialization.json)
}
