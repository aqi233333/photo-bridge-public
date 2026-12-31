-keepclasseswithmembernames,includedescriptorclasses class * {
    native <methods>;
}

-keepclassmembers class * {
    @JvmStatic <methods>;
}

-keepclassmembers,allowoptimization class * implements com.photobridge.engine.raw.RawProgress {
    public boolean current();
}

-keepclassmembers,allowoptimization class * implements com.photobridge.engine.raw.RawRecipeCallbacks {
    public com.photobridge.engine.raw.RawDcpInput resolveProfile(java.lang.String, java.lang.String);
    public long size(int, int);
    public android.graphics.Bitmap allocate(int, int);
    public void fail(java.lang.String, java.lang.String);
}
-keep,allowoptimization class com.photobridge.engine.raw.RawDcpInput {
    <fields>;
}
