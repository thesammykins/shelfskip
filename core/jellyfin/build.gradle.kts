plugins {
    alias(libs.plugins.player.jvm.library)
}

dependencies {
    api(projects.core.model)
    api(libs.okhttp)
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.kotlinx.serialization.json)
}
