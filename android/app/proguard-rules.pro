# kotlinx.serialization ships its own consumer rules; keep model classes' serializers.
-keepclassmembers @kotlinx.serialization.Serializable class app.vraimo.data.** {
    *** Companion;
    kotlinx.serialization.KSerializer serializer(...);
}
