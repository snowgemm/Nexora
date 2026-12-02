# Rust Core is reached through Java/Kotlin -> JNI symbol names.
# Keep the bridge class and its external method names stable for native lookup.
-keep class com.snowgemm.nexora.core.NexoraNative {
    *;
}

# Native GameActivity host uses a JNI entry point resolved by its exact class/method name.
-keep class com.snowgemm.nexora.runtime.BedrockRuntimeActivity {
    *;
}
