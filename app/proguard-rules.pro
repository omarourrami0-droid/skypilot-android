-keep class com.skypilot.agent.shizuku.ShizukuUserService { *; }
-dontwarn rikka.shizuku.**
-dontwarn okhttp3.**
-dontwarn okio.**

# Strip verbose/debug/info logs from release builds so diagnostics never expose runtime metadata
-assumenosideeffects class android.util.Log {
    public static int v(...);
    public static int d(...);
    public static int i(...);
}
