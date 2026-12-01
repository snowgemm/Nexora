# Rust Core is reached through Java/Kotlin -> JNI symbol names.
# Keep the bridge class and its external method names stable for native lookup.
-keep class com.snowgemm.nexora.core.NexoraNative {
    *;
}

# Shizuku loads the UserService by class name and invokes its AIDL contract.
# Keep the service and generated Binder contract stable under R8.
-keep class com.snowgemm.nexora.storage.shizuku.NexoraShizukuUserService { *; }
-keep interface com.snowgemm.nexora.storage.shizuku.INexoraStorageProbe { *; }
-keep class com.snowgemm.nexora.storage.shizuku.INexoraStorageProbe$Stub { *; }
-keep class com.snowgemm.nexora.storage.shizuku.INexoraStorageProbe$Stub$Proxy { *; }
