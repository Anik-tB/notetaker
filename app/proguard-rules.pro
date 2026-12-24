# ink library uses JNI
-keep class androidx.ink.** { *; }
-keep class com.google.mlkit.** { *; }
# OpenCV native JNI bindings
-keep class org.opencv.** { *; }
-keepclassmembers class org.opencv.** {
    native <methods>;
    native <fields>;
}
-dontwarn org.opencv.**
# Anthropic Java SDK (Jackson reflection + Kotlin metadata)
-keep class com.anthropic.** { *; }
-keep class com.fasterxml.jackson.** { *; }
-keepattributes Signature,*Annotation*,InnerClasses,EnclosingMethod,KotlinMetadata
-dontwarn com.fasterxml.jackson.**
-dontwarn org.slf4j.**
-dontwarn okhttp3.internal.**
-dontwarn java.beans.**
-dontwarn javax.annotation.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
# Please add these rules to your existing keep rules in order to suppress warnings.
# This is generated automatically by the Android Gradle plugin.
-dontwarn java.lang.reflect.AnnotatedParameterizedType
-dontwarn java.lang.reflect.AnnotatedType
-dontwarn com.github.victools.**
# Credential Manager (Google sign-in)
-if class androidx.credentials.CredentialManager
-keep class androidx.credentials.playservices.** { *; }
