# Keep Kotlinx Serialization models
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.AnnotationsKt
-keepclassmembers class kotlinx.serialization.json.** { *** Companion; }
-keepclasseswithmembers class kotlinx.serialization.json.** { kotlinx.serialization.KSerializer serializer(...); }
-keep,includedescriptorclasses class com.freeslot.app.**$$serializer { *; }
-keepclassmembers class com.freeslot.app.** { *** Companion; }
-keepclasseswithmembers class com.freeslot.app.** { kotlinx.serialization.KSerializer serializer(...); }
