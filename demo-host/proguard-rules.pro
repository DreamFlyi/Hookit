# The module binds this diagnostic across APK class loaders.
-keep class com.dreamfly.hookit.demo.DemoActivity {
    public static java.util.concurrent.Callable nativeHookProbe;
}
