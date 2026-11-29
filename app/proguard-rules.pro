-adaptresourcefilecontents META-INF/xposed/java_init.list
-keepattributes RuntimeVisibleAnnotations

# manifest 里按类名声明的组件（Activity/TileService）：被 -repackageclasses 改名后
# manifest 解析得到 ClassNotFoundException（实测：3.40 的 am start 报
# "Activity class {com.example.flipunlock/...PermDeclareAutoActivity} does not exist"）。
-keep class com.example.flipunlock.PermDeclareAutoActivity { *; }
-keep class com.example.flipunlock.NativeSettingsActivity { *; }
-keep class com.example.flipunlock.AppListPermActivity { *; }
-keep class com.example.flipunlock.NativeSettingsTile { *; }
-keep class com.example.flipunlock.CameraSettingsTile { *; }

-keep,allowobfuscation,allowoptimization public class * extends io.github.libxposed.api.XposedModule {
    public <init>(...);
    public void onModuleLoaded(...);
    public void onPackageReady(...);
    public void onSystemServerStarting(...);
}
-keep,allowshrinking,allowoptimization,allowobfuscation class ** implements io.github.libxposed.api.XposedInterface$Hooker
-keepclassmembers,allowoptimization class ** implements io.github.libxposed.api.XposedInterface$Hooker {
    public *** intercept(...);
}

-repackageclasses
-allowaccessmodification
