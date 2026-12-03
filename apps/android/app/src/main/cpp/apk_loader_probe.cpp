extern "C" int nexora_apk_loader_probe_dependency_value(void);

extern "C" __attribute__((visibility("default")))
int nexora_apk_loader_probe_value(void) {
    return nexora_apk_loader_probe_dependency_value() + 1;
}
