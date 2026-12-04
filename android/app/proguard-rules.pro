# kotlinx.serialization: keep generated serializers for our models.
-keepclassmembers class com.smarthommy.app.data.model.** {
    *** Companion;
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class com.smarthommy.app.data.model.**$$serializer { *; }
