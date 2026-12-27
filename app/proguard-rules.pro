-dontobfuscate

# Injekt reads the injected type from the generic superclass of its type tokens
-keepattributes Signature
-keep,allowshrinking class * extends uy.kohesive.injekt.api.FullTypeReference

# Keep common dependencies used in extensions
-keep,allowoptimization class androidx.preference.** { public protected *; }
-keep,allowoptimization class kotlin.** { public protected *; }
-keep,allowoptimization class kotlinx.coroutines.** { public protected *; }
-keep,allowoptimization class kotlinx.serialization.** { public protected *; }
-keep,allowoptimization class kotlin.time.** { public protected *; }
-keep,allowoptimization class okhttp3.** { public protected *; }
-keep,allowoptimization class okio.** { public protected *; }
-keep,allowoptimization class org.jsoup.** { public protected *; }
-keep,allowoptimization class rx.** { public protected *; }
-keep,allowoptimization class app.cash.quickjs.** { public protected *; }
-keep,allowoptimization class uy.kohesive.injekt.** { public protected *; }
-keep,allowoptimization class com.squareup.zstd.** { public protected *; }

-keepclassmembers class * implements java.io.Serializable {
    java.lang.Object writeReplace();
    java.lang.Object readResolve();
}

# Provided by the OEM at runtime when supported
-dontwarn androidx.window.extensions.**
-dontwarn androidx.window.sidecar.**

##---------------Begin: proguard configuration for RxJava 1.x  ----------
-dontwarn sun.misc.**

-keepclassmembers class rx.internal.util.unsafe.*ArrayQueue*Field* {
   long producerIndex;
   long consumerIndex;
}

-keepclassmembers class rx.internal.util.unsafe.BaseLinkedQueueProducerNodeRef {
    rx.internal.util.atomic.LinkedQueueNode producerNode;
}

-keepclassmembers class rx.internal.util.unsafe.BaseLinkedQueueConsumerNodeRef {
    rx.internal.util.atomic.LinkedQueueNode consumerNode;
}

-dontnote rx.internal.util.PlatformDependent
##---------------End: proguard configuration for RxJava 1.x  ----------

##---------------Begin: proguard configuration for okhttp  ----------
-keepclasseswithmembers class okhttp3.MultipartBody$Builder { *; }
##---------------End: proguard configuration for okhttp  ----------

##---------------Begin: proguard configuration for kotlinx.serialization  ----------
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.** # core serialization annotations

# kotlinx-serialization-json specific. Add this if you have java.lang.NoClassDefFoundError kotlinx.serialization.json.JsonObjectSerializer
-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}

-keep,includedescriptorclasses class eu.kanade.**$$serializer { *; }
-keepclassmembers class eu.kanade.** {
    *** Companion;
}
-keepclasseswithmembers class eu.kanade.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class mihon.feature.search.**$$serializer { *; }
-keepclassmembers class mihon.feature.search.** {
    *** Companion;
}
-keepclasseswithmembers class mihon.feature.search.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class mihon.feature.profile.**$$serializer { *; }
-keepclassmembers class mihon.feature.profile.** {
    *** Companion;
}
-keepclasseswithmembers class mihon.feature.profile.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class mihon.feature.chapter.**$$serializer { *; }
-keepclassmembers class mihon.feature.chapter.** {
    *** Companion;
}
-keepclasseswithmembers class mihon.feature.chapter.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class mihon.feature.library.**$$serializer { *; }
-keepclassmembers class mihon.feature.library.** {
    *** Companion;
}
-keepclasseswithmembers class mihon.feature.library.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class mihon.feature.download.**$$serializer { *; }
-keepclassmembers class mihon.feature.download.** {
    *** Companion;
}
-keepclasseswithmembers class mihon.feature.download.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class mihon.feature.tracking.**$$serializer { *; }
-keepclassmembers class mihon.feature.tracking.** {
    *** Companion;
}
-keepclasseswithmembers class mihon.feature.tracking.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class mihon.feature.migration.**$$serializer { *; }
-keepclassmembers class mihon.feature.migration.** {
    *** Companion;
}
-keepclasseswithmembers class mihon.feature.migration.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class mihon.feature.portable.**$$serializer { *; }
-keepclassmembers class mihon.feature.portable.** {
    *** Companion;
}
-keepclasseswithmembers class mihon.feature.portable.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep class mihon.feature.download.CbzCompactionWorker {
    public <init>(android.content.Context, androidx.work.WorkerParameters);
}

-keep class kotlinx.serialization.**
-keepclassmembers class kotlinx.serialization.** {
    <methods>;
}
##---------------End: proguard configuration for kotlinx.serialization  ----------

# XmlUtil
-keep public enum nl.adaptivity.xmlutil.EventType { *; }

# Firebase
-keep class com.google.firebase.installations.** { *; }
-keep interface com.google.firebase.installations.** { *; }

# KotlinX Datetime
-keep,allowoptimization class kotlinx.datetime.** { public protected *; }

# Methods called by Shizuku only
-keepclassmembers class mihon.app.shizuku.ShellInterface {
    public <init>();
    public void destroy();
}

# Rust msync-core UniFFI + JNA bindings (libmsync_uniffi.so)
-keep class com.sun.jna.** { *; }
-keep class * implements com.sun.jna.** { *; }
-keep interface * extends com.sun.jna.Callback { *; }
-keep class uniffi.msync_uniffi.** { *; }
-dontwarn com.sun.jna.**
-dontwarn java.awt.**

# Fork kotlinx.serialization models (scoped to serializers instead of blanket package keeps so R8 can shrink UI code)
-keep,includedescriptorclasses class mihon.feature.manga.**$$serializer { *; }
-keepclassmembers class mihon.feature.manga.** { *** Companion; }
-keepclasseswithmembers class mihon.feature.manga.** { kotlinx.serialization.KSerializer serializer(...); }
-keep,includedescriptorclasses class mihon.feature.sync.**$$serializer { *; }
-keepclassmembers class mihon.feature.sync.** { *** Companion; }
-keepclasseswithmembers class mihon.feature.sync.** { kotlinx.serialization.KSerializer serializer(...); }
-keep,includedescriptorclasses class mihon.feature.social.**$$serializer { *; }
-keepclassmembers class mihon.feature.social.** { *** Companion; }
-keepclasseswithmembers class mihon.feature.social.** { kotlinx.serialization.KSerializer serializer(...); }
-keep,includedescriptorclasses class mihon.feature.discovery.**$$serializer { *; }
-keepclassmembers class mihon.feature.discovery.** { *** Companion; }
-keepclasseswithmembers class mihon.feature.discovery.** { kotlinx.serialization.KSerializer serializer(...); }
-keep,includedescriptorclasses class mihon.sync.**$$serializer { *; }
-keepclassmembers class mihon.sync.** { *** Companion; }
-keepclasseswithmembers class mihon.sync.** { kotlinx.serialization.KSerializer serializer(...); }
