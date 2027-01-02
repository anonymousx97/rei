# Rei ProGuard Rules

# Keep the accessibility service (instantiated by Android framework via reflection)
-keep class com.anonymousx97.rei.service.AssistantService { <init>(); }

# Keep enum values used in JSON serialization via CommandType.valueOf()
-keepclassmembers enum com.anonymousx97.rei.model.CommandType {
    public static **[] values();
    public static ** valueOf(java.lang.String);
}

# Preserve line numbers for readable crash stack traces
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# Chaquopy JNI bridge & host classes called dynamically from Python
-keep class com.chaquo.python.** { *; }
-dontwarn com.chaquo.python.**
-keep class com.anonymousx97.rei.py.HostBridge { public *; }
-keep class com.anonymousx97.rei.py.PythonHost { public *; }

# Remove debug logging in release
-assumenosideeffects class android.util.Log {
    public static int v(...);
    public static int d(...);
    public static int i(...);
    public static int w(...);
    public static int e(...);
}
