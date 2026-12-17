# NextLib calls Java from native code by name.
-keep class io.github.anilbeesetti.nextlib.** { *; }

# SystemBase.equals compares runtime classes. Merging systems makes registration fail.
-keepnames class * extends com.meta.spatial.core.SystemBase

# MR Utility Kit resolves its callbacks by name even for unused trackable types.
-keepclassmembers,includedescriptorclasses class com.meta.spatial.mruk.MRUKNative { static <methods>; }

# MRUKNative.isPositionInRoom reads the position directly through JNI.
-keepclassmembers class com.meta.spatial.core.Vector3 {
    float x;
    float y;
    float z;
}
