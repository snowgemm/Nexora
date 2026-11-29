#![deny(unsafe_code)]

//! Minimal JNI surface for Android.
//!
//! Keep Android framework types out of nexora-core. The JNI crate is an adapter:
//! it validates arguments, translates errors, and delegates portable work to Core.

use jni::EnvUnowned;
use jni::errors::{Result as JniResult, ThrowRuntimeExAndDefault};
use jni::objects::{JObject, JString};
use jni::strings::JNIString;
use nexora_core::SafeArchivePath;

const CORE_VERSION: &str = concat!("Nexora Core ", env!("CARGO_PKG_VERSION"));

/// Validate and normalize a portable archive path using the exact Rust Core rules.
pub fn validate_archive_path(input: &str) -> Result<String, nexora_core::ArchivePathError> {
    SafeArchivePath::parse(input).map(|path| path.as_str().to_owned())
}

#[allow(unsafe_code)]
#[jni::jni_mangle("com.snowgemm.nexora.core.NexoraNative", "nativeCoreVersion")]
pub fn native_core_version<'local>(
    mut unowned_env: EnvUnowned<'local>,
    _this: JObject<'local>,
) -> JString<'local> {
    unowned_env
        .with_env(|env| -> JniResult<_> { JString::from_str(env, CORE_VERSION) })
        .resolve::<ThrowRuntimeExAndDefault>()
}

#[allow(unsafe_code)]
#[jni::jni_mangle("com.snowgemm.nexora.core.NexoraNative", "nativeValidateArchivePath")]
pub fn native_validate_archive_path<'local>(
    mut unowned_env: EnvUnowned<'local>,
    _this: JObject<'local>,
    input: JString<'local>,
) -> JString<'local> {
    unowned_env
        .with_env(|env| -> JniResult<_> {
            let input = input.try_to_string(env)?;
            match validate_archive_path(&input) {
                Ok(path) => JString::from_str(env, path),
                Err(error) => {
                    let message = JNIString::new(error.to_string());
                    env.throw_new(
                        jni::jni_str!("java/lang/IllegalArgumentException"),
                        message.borrowed(),
                    )?;
                    Ok(JString::null())
                }
            }
        })
        .resolve::<ThrowRuntimeExAndDefault>()
}

#[cfg(test)]
mod tests {
    use super::validate_archive_path;

    #[test]
    fn delegates_portable_path_normalization_to_core() {
        assert_eq!(
            validate_archive_path("worlds\\save\\level.dat").unwrap(),
            "worlds/save/level.dat"
        );
    }

    #[test]
    fn rejects_traversal_using_core_validation() {
        assert!(validate_archive_path("../outside").is_err());
        assert!(validate_archive_path("C:\\outside\\file.dat").is_err());
    }

    #[test]
    fn rejects_reserved_device_names_using_core_validation() {
        assert!(validate_archive_path("worlds/CON.txt").is_err());
    }
}
