# NextLib's FFmpeg decoders call back into their Java classes from native code by name.
-keep class io.github.anilbeesetti.nextlib.** { *; }

# Readable stack traces and profiles from the box. Shrinking and optimising still apply.
-dontobfuscate
