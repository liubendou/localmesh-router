# Keep source file & line numbers for readable crash stack traces
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# Keep JNI bridge class and all 14 native entrypoints intact under R8
-keep class org.localmesh.router.bridge.MeshRouterBridge { *; }
-keepclasseswithmembernames class org.localmesh.router.bridge.MeshRouterBridge {
    native <methods>;
}

# Preserve Compose Runtime & Parcelable metadata used by Quickie QR results
-keepclassmembers class * implements android.os.Parcelable {
    public static final android.os.Parcelable$Creator CREATOR;
}
