# Proguard / R8 rules for LiuKoushuiHub
-keepattributes *Annotation*,Signature,InnerClasses,EnclosingMethod,JavascriptInterface

# App data models and encrypted security vault records (Kotlinx Serialization DTOs, enums, serializers, companions)
-keep class online.liukoushuiblog.hub.data.model.** { *; }
-keep class online.liukoushuiblog.hub.core.security.** { *; }
-keep class online.liukoushuiblog.hub.core.agent.** { *; }

# Retrofit API interfaces and suspend return/parameter generic signatures
-keep,allowobfuscation interface online.liukoushuiblog.hub.data.api.** { *; }
-keepclasseswithmembers interface online.liukoushuiblog.hub.data.api.** {
    <methods>;
}

# Glance widgets, WorkManager workers (persisted by FQCN in WorkSpec SQLite), and Notification components
-keep class online.liukoushuiblog.hub.widget.** { *; }
-keep class online.liukoushuiblog.hub.core.notification.** { *; }
-dontwarn android.app.Notification$ProgressStyle*
-keep class online.liukoushuiblog.hub.core.sync.OfflineSyncWorker { *; }
-keep class online.liukoushuiblog.hub.core.sync.OpsHealthAlertWorker { *; }

# WebView JS Bridges (e.g. HubImageBridge in PostDetailScreen)
-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}
-keepclassmembers class online.liukoushuiblog.hub.ui.blog.**$* {
    @android.webkit.JavascriptInterface <methods>;
}

# Kotlinx Serialization
-keepclassmembers class * {
    *** Companion;
}
-keepclasseswithmembers class * {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,allowobfuscation,allowshrinking class * {
    <fields>;
}

# Retrofit & OkHttp & Ktor & JetBrains Koog
-dontwarn okhttp3.**
-dontwarn retrofit2.**
-dontwarn javax.annotation.**
-dontwarn io.ktor.**
-dontwarn org.slf4j.**
-dontwarn kotlinx.atomicfu.**
-dontwarn ai.koog.**
-dontwarn kotlinx.schema.**
-dontwarn io.github.oshai.**
-dontwarn com.google.auto.value.**
-dontwarn io.opentelemetry.**
-keep class io.ktor.client.engine.okhttp.** { *; }
-keep class io.ktor.client.plugins.** { *; }
-keep class io.ktor.serialization.** { *; }
-keep class ai.koog.** { *; }
-keep class io.github.oshai.kotlinlogging.** { *; }
-keep class org.slf4j.** { *; }
-keep class online.liukoushuiblog.hub.core.rag.** { *; }

# Room
-keep class * extends androidx.room.RoomDatabase {
    <init>();
}
-dontwarn androidx.room.paging.**

# A3 换号不重启：dynamicDao 动态代理实现 DAO 接口。必须保留 DAO 接口，禁止 R8 单实现去虚化
# （否则 R8 会生成 check-cast TodoDao_Impl，$Proxy 强转崩溃）
-keep interface online.liukoushuiblog.hub.core.database.*Dao { *; }
