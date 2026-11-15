# OHpanel's rules for R8 (release builds). Generous on purpose: the server side reaches much by reflection or by
# name, and a stripped class shows only on the panel, at run time.

# Ktor and Netty: engines, codecs and channels found by name, Netty's platform probing
-keep class io.ktor.** { *; }
-keep class io.netty.** { *; }
-dontwarn io.netty.**
-dontwarn io.ktor.**

# Bouncy Castle: algorithms registered and looked up by name (the CA, PKCS#12, PEM)
-keep class org.bouncycastle.** { *; }
-dontwarn org.bouncycastle.**

# jmDNS (mDNS announcement)
-keep class javax.jmdns.** { *; }
-dontwarn javax.jmdns.**
# the MQTT client (relay/RelayBus): its network modules found by ServiceLoader, its messages from a ResourceBundle
-keep class org.eclipse.paho.mqttv5.** { *; }
-dontwarn org.eclipse.paho.**

# what the JVM libraries above refer to and Android does not have (never reached on the panel)
-dontwarn org.slf4j.**
-dontwarn org.apache.log4j.**
-dontwarn org.apache.logging.log4j.**
-dontwarn org.conscrypt.**
-dontwarn org.eclipse.jetty.**
-dontwarn org.jboss.marshalling.**
-dontwarn com.aayushatharva.brotli4j.**
-dontwarn com.github.luben.zstd.**
-dontwarn com.jcraft.jzlib.**
-dontwarn com.ning.compress.**
-dontwarn com.oracle.svm.**
-dontwarn lzma.sdk.**
-dontwarn net.jpountz.**
-dontwarn reactor.blockhound.**
-dontwarn sun.security.**
-dontwarn java.lang.management.**
-dontwarn javax.naming.**

# kotlinx.serialization: the classes the API answers with (their generated serializers)
-keepattributes *Annotation*, InnerClasses, Signature, EnclosingMethod
-keepclassmembers @kotlinx.serialization.Serializable class net.bruestel.ohpanel.** {
    *** Companion;
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class net.bruestel.ohpanel.**$$serializer { *; }

# the stack traces in the log still name OHpanel's own classes and lines
-keepattributes SourceFile, LineNumberTable
-keepnames class net.bruestel.ohpanel.** { *; }
