plugins {
    alias(libs.plugins.player.android.library)
    alias(libs.plugins.ksp)
}

dependencies {
    api(projects.core.model)
    // The app’s Application is WorkManager’s configuration provider.
    api(libs.androidx.work.runtime)
    implementation(projects.core.diagnostics)
    implementation(libs.androidx.room.runtime)
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.kotlinx.coroutines.android)
    ksp(libs.androidx.room.compiler)
}

ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
}
