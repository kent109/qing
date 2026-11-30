# Add project specific ProGuard rules here.
# You can control the set of applied configuration files using the
# proguardFiles setting in build.gradle.
#
# For more details, see
#   http://developer.android.com/guide/developing/tools/proguard.html

# 保留堆栈跟踪的行号信息，便于定位崩溃
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# 保留注解和泛型信息
-keepattributes *Annotation*,Signature,Exceptions,InnerClasses,EnclosingMethod

# 保留 native 方法不被混淆
-keepclasseswithmembernames class * {
    native <methods>;
}

# 保留 Parcelable 实现类
-keep class * implements android.os.Parcelable {
    public static final android.os.Parcelable$Creator *;
}

# 保留 Serializable 类
-keepclassmembers class * implements java.io.Serializable {
    static final long serialVersionUID;
    private static final java.io.ObjectStreamField[] serialPersistentFields;
    private void writeObject(java.io.ObjectOutputStream);
    private void readObject(java.io.ObjectInputStream);
    java.lang.Object writeReplace();
    java.lang.Object readResolve();
}

# ============================================================
# 项目自身类（精细化 keep）
# App 代码无 Class.forName/getDeclaredField 反射点，无反射依赖的类
# 全部交给 R8 裁剪混淆。仅保留「按字段名访问」的 Gson 模型类：
#   - EqualizerConfig / PlaylistExportData 无 @SerializedName，
#     字段名即 JSON key，混淆会改变导出/导入格式；
#   - UpdateHelper$VersionInfo 已用 @SerializedName 标注全部字段，
#     保留整类以防后续新增字段漏标注。
# 清单/布局 XML 引用的组件、Glide 模块由 AGP 自动生成规则保留；
# Room 经生成代码直接引用，同样无需 keep。
# QingApplication 由清单引用自动保留，无需显式规则。
# 注意：混淆后 release 日志/崩溃栈中类名不再是 com.gemform.qing 原名，
# 需用 mapping.txt 反解（CallStack.callerTrace 的包名前缀过滤随之失效，仅影响诊断日志）。
# ============================================================

# Gson 模型类
-keep class com.gemform.qing.equalizer.EqualizerConfig { *; }
-keep class com.gemform.qing.model.PlaylistExportData { *; }
-keep class com.gemform.qing.util.UpdateHelper$VersionInfo { *; }

# Room Entity / DAO 注解保留
-keepclassmembers class ** {
    @androidx.room.* <fields>;
    @androidx.room.* <methods>;
}

# ============================================================
# OkHttp / Okio
# ============================================================
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn javax.annotation.**
-keepnames class okhttp3.internal.publicsuffix.PublicSuffixDatabase

# ============================================================
# Gson（不再整库 keep：gson 2.10.1 JAR 自带 consumer 规则，
# 此处按官方示例保留反射所需的 TypeToken/Type 与适配器接口）
# ============================================================
-keepattributes Signature
-keepattributes *Annotation*
-dontwarn sun.misc.**
-keep class com.google.gson.reflect.TypeToken { *; }
-keep class * extends com.google.gson.reflect.TypeToken
-keep public class * implements java.lang.reflect.Type
-keep class * implements com.google.gson.TypeAdapterFactory
-keep class * implements com.google.gson.JsonSerializer
-keep class * implements com.google.gson.JsonDeserializer

# ============================================================
# Glide
# ============================================================
-keep public class * implements com.bumptech.glide.module.GlideModule
-keep class * extends com.bumptech.glide.module.AppGlideModule
-keep public enum com.bumptech.glide.load.ImageHeaderParser$** {
    **[] $VALUES;
    public *;
}
-dontwarn com.bumptech.glide.**

# ============================================================
# LrcView (JitPack: com.github.bifan-wei:LrcView)
# ============================================================
-keep class com.github.bifan_wei.lrcview.** { *; }
-dontwarn com.github.bifan_wei.lrcview.**

# ============================================================
# Kyrie (矢量动画库，反射访问私有字段：保留字段名即可，
# 类本身允许裁剪/混淆，未使用的类不再整体保留)
# ============================================================
-keepclassmembers class com.github.alexjlockwood.kyrie.** { <fields>; }
-dontwarn com.github.alexjlockwood.kyrie.**

# ============================================================
# SmartRefreshLayout
# ============================================================
-keep class com.scwang.smart.refresh.** { *; }
-dontwarn com.scwang.smart.refresh.**

# ============================================================
# DocumentFile (SAF)
# ============================================================
-keep class androidx.documentfile.provider.** { *; }
-dontwarn androidx.documentfile.provider.**

# ============================================================
# openccjava（简繁转换）
# ============================================================
-keep class openccjava.** { *; }
-dontwarn openccjava.**

# ============================================================
# pinyin4j（拼音转换）
# ============================================================
-keep class net.sourceforge.pinyin4j.** { *; }
-dontwarn net.sourceforge.pinyin4j.**

# ============================================================
# WaveSideBar
# ============================================================
-keep class com.github.nanchen2251.** { *; }
-dontwarn com.github.nanchen2251.**

# ============================================================
# SwitchButton
# ============================================================
-keep class com.github.zcweng.switchbutton.** { *; }
-dontwarn com.github.zcweng.switchbutton.**

# ============================================================
# Kotlin 协程
# ============================================================
-keepnames class kotlinx.coroutines.internal.MainDispatcherFactory {}
-keepnames class kotlinx.coroutines.CoroutineExceptionHandler {}
-keepclassmembernames class kotlinx.** {
    volatile <fields>;
}
-dontwarn kotlinx.coroutines.**

# ============================================================
# Kotlinx Serialization
# ============================================================
-dontwarn kotlinx.serialization.**

# ============================================================
# media3-decoder-ape（本地 AAR：files() 不携带 consumer 规则）
# native 层通过 FindClass + RegisterNatives 严格按名绑定，
# read(ByteBuffer) 回调由 native GetMethodID 按名查找
# ============================================================
-keep class io.github.eugenedibtsev.media3.ape.ApeDecoderJni {
    native <methods>;
    int read(java.nio.ByteBuffer);
}
-keep class io.github.eugenedibtsev.media3.ape.ApeLibrary {
    native <methods>;
}
-keep class io.github.eugenedibtsev.media3.ape.ApeSupport {
    public <methods>;
}
-keep class io.github.eugenedibtsev.media3.ape.ApeExtractorsFactory {
    public <methods>;
}
-keep class io.github.eugenedibtsev.media3.ape.ApeExtractor {
    public <fields>;
    public <methods>;
}
-keep class io.github.eugenedibtsev.media3.ape.ApeStreamMetadata {
    public <fields>;
    public <methods>;
}
-keep class io.github.eugenedibtsev.media3.ape.ApeDecoderException {
    public <fields>;
    public <methods>;
}