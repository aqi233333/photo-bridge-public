-keep class com.photobridge.engine.gpu.nativebridge.NativeGpu { *; }
-keep interface com.photobridge.engine.gpu.nativebridge.NativeGpu$RenderStepAction { *; }
-keep interface com.photobridge.engine.gpu.nativebridge.NativeGpu$RenderAssetSource { *; }
-keep class com.photobridge.engine.gpu.GpuFailure { *; }
-keep class com.photobridge.engine.gpu.GpuFailure$Code { *; }
-keep class com.photobridge.engine.color.PortraitSkinMaskWeights { *; }
-keep,includedescriptorclasses class com.photobridge.engine.gpu.nativebridge.NativeMaskInput { *; }
-keep,allowoptimization interface kotlin.jvm.functions.Function0 {
    java.lang.Object invoke();
}
-keepclassmembers,allowoptimization class com.photobridge.engine.gpu.** implements kotlin.jvm.functions.Function0 {
    public java.lang.Object invoke();
}
-keep class com.photobridge.engine.color.PortraitSkinRangeLimit { *; }
