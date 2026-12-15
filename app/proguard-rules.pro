# kotlinx.serialization
-keepattributes *Annotation*, InnerClasses
-keepclassmembers class com.willy.mailbrief.** { *** Companion; }
-keepclasseswithmembers class com.willy.mailbrief.** { kotlinx.serialization.KSerializer serializer(...); }

# MSAL
-keep class com.microsoft.identity.** { *; }
-dontwarn com.microsoft.identity.**
-dontwarn edu.umd.cs.findbugs.annotations.**
