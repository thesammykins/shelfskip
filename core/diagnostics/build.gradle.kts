plugins {
    alias(libs.plugins.player.jvm.library)
}

lint {
    // This check applies only to Android API 18 and older. The app starts at API 29.
    disable += "TrulyRandom"
}
