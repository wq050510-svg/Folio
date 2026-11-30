# Keep Kotlinx Serialization models
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.AnnotationsKt
-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class com.personal.folio.**$$serializer { *; }
-keepclassmembers class com.personal.folio.** {
    *** Companion;
}
-keepclasseswithmembers class com.personal.folio.** {
    kotlinx.serialization.KSerializer serializer(...);
}
