-keep,allowoptimization class com.photobridge.stitch.nativebridge.NativeStitch {
    native <methods>;
}
-keep,allowoptimization class com.photobridge.stitch.nativebridge.NativeResult {
    public <init>();
    <fields>;
}
-keepclassmembers,allowoptimization class * implements com.photobridge.stitch.nativebridge.NativeCallbacks {
    public void onProgress(java.lang.String, double);
    public boolean isCancelled();
}

-keepclassmembers class * implements com.photobridge.stitch.RegionPixels {
    public void getPixels(...);
}
