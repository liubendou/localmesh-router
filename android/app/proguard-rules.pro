# Keep source file & line numbers for readable crash stack traces
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# Keep JNI bridge class and all native entrypoints intact under R8
-keep class org.localmesh.router.bridge.MeshRouterBridge { *; }
