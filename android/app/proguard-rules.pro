# kotlinx.serialization models
-keepattributes *Annotation*,Signature,InnerClasses,EnclosingMethod,RuntimeVisibleAnnotations
-keep,includedescriptorclasses class com.openvibes.pingset.data.**$$serializer { *; }
-keepclassmembers class com.openvibes.pingset.data.** {
    *** Companion;
    kotlinx.serialization.KSerializer serializer(...);
}
-keep @kotlinx.serialization.Serializable class com.openvibes.pingset.data.** { *; }

# WebRTC native bindings
-keep class org.webrtc.** { *; }
-dontwarn org.webrtc.**
-dontwarn javax.annotation.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
