# Mail Changer — release rules
# JavaMail (com.sun.mail:android-mail) ships ServiceLoader entries that R8 strips by default.
-keep class javax.mail.** { *; }
-keep class com.sun.mail.** { *; }
-dontwarn javax.mail.**
-dontwarn com.sun.mail.**

# kotlinx-serialization keeps generated serializers for reflected models
-keepattributes *Annotation*, InnerClasses
-keepclassmembers class com.app.mailchanger.data.model.** {
    *** Companion;
}
-keepclasseswithmembers class com.app.mailchanger.data.model.** {
    kotlinx.serialization.KSerializer serializer(...);
}
