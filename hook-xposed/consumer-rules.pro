-keep class com.prismkit.toolbox.hook.XposedStatusBridge {
    public static boolean isSelfHooked();
    public static boolean isModuleActive();
}
-keep class com.prismkit.toolbox.hook.PrismKitHookEntry { *; }
-keep class com.prismkit.toolbox.hook.PrismKitHookEntry_YukiHookXposedInit { *; }
-dontwarn de.robv.android.xposed.**
