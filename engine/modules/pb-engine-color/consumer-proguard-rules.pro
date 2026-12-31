-keepclasseswithmembernames,includedescriptorclasses class * {
    native <methods>;
}

-keepclassmembers class * {
    @JvmStatic <methods>;
}

-keepclassmembers,allowoptimization class * implements com.photobridge.engine.color.WarpRasterProgress {
    public boolean current();
}

-keepclassmembers,allowoptimization class com.photobridge.engine.color.NativeColor$PipelineCallbacks {
    public boolean current();
    public void applyBase(android.graphics.Bitmap);
    public android.graphics.Bitmap warp(android.graphics.Bitmap);
    public float[] lut(int);
    public void fail(int, int);
}
