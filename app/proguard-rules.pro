-adaptresourcefilecontents META-INF/xposed/java_init.list
-keepattributes RuntimeVisibleAnnotations

# 「系统应用权限声明」代答 Activity（2026-11-29）：只由 manifest + system_server 里的类名字符串引用，
# 被 -repackageclasses 改名后 manifest 解析得到 ClassNotFoundException
# （实测：am start 报 "Activity class {com.example.flipunlock/...PermDeclareAutoActivity} does not exist"）。
-keep class com.example.flipunlock.PermDeclareAutoActivity { *; }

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
