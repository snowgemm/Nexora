//! Path-based discovery of Microsoft Store (MSIX) Minecraft installations.
//!
//! The caller supplies the user's `%LOCALAPPDATA%` directory so the same logic
//! runs under unit tests on any host; the desktop shell passes the real value
//! on Windows. Discovery only inspects package directory structure — it never
//! reads game data, saves, or entitlement state, and it makes no licensing or
//! publisher-identity claim. Presence of a package directory is not proof that
//! the installation is licensed, up to date, or launchable; the supported
//! launch hand-off is validated separately on a real Windows machine.

/// Package family name of the retail Minecraft for Windows (MSIX) package.
pub const RETAIL_PACKAGE_FAMILY: &str = "Microsoft.MinecraftWindows_8wekyb3d8bbwe";

/// Package family name of the Minecraft Preview (MSIX) package.
pub const PREVIEW_PACKAGE_FAMILY: &str = "Microsoft.MinecraftUWP_8wekyb3d8bbwe";

/// Which Store package variant was found.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum StoreEdition {
    Retail,
    Preview,
}

impl StoreEdition {
    pub fn as_str(self) -> &'static str {
        match self {
            StoreEdition::Retail => "retail",
            StoreEdition::Preview => "preview",
        }
    }
}

/// One discovered Microsoft Store Minecraft package.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct StoreMinecraftInstall {
    pub package_family: String,
    pub edition: StoreEdition,
    /// `<local>/Packages/<family>/LocalState/games/com.mojang`
    pub content_root: std::path::PathBuf,
    pub has_worlds: bool,
    pub has_resource_packs: bool,
    pub has_behavior_packs: bool,
}

impl StoreMinecraftInstall {
    pub fn worlds_dir(&self) -> std::path::PathBuf {
        self.content_root.join("minecraftWorlds")
    }

    pub fn resource_packs_dir(&self) -> std::path::PathBuf {
        self.content_root.join("resource_packs")
    }

    pub fn behavior_packs_dir(&self) -> std::path::PathBuf {
        self.content_root.join("behavior_packs")
    }
}

/// Scan `<local_app_data>/Packages` for the known Minecraft Store package
/// families whose `LocalState/games/com.mojang` content root exists.
///
/// Returns at most one entry per package family, in a stable order. A missing
/// directory, a non-directory content root, or a package without its content
/// root is skipped rather than reported as an installation.
pub fn discover_store_minecraft(local_app_data: &std::path::Path) -> Vec<StoreMinecraftInstall> {
    const CANDIDATES: [(&str, StoreEdition); 2] = [
        (RETAIL_PACKAGE_FAMILY, StoreEdition::Retail),
        (PREVIEW_PACKAGE_FAMILY, StoreEdition::Preview),
    ];

    let packages_root = local_app_data.join("Packages");
    CANDIDATES
        .into_iter()
        .filter_map(|(family, edition)| {
            let content_root = packages_root
                .join(family)
                .join("LocalState")
                .join("games")
                .join("com.mojang");
            if !content_root.is_dir() {
                return None;
            }
            let has_worlds = content_root.join("minecraftWorlds").is_dir();
            let has_resource_packs = content_root.join("resource_packs").is_dir();
            let has_behavior_packs = content_root.join("behavior_packs").is_dir();
            Some(StoreMinecraftInstall {
                package_family: family.to_owned(),
                edition,
                content_root,
                has_worlds,
                has_resource_packs,
                has_behavior_packs,
            })
        })
        .collect()
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::path::{Path, PathBuf};
    use std::sync::atomic::{AtomicU64, Ordering};

    static COUNTER: AtomicU64 = AtomicU64::new(0);

    fn temp_root(tag: &str) -> PathBuf {
        let unique = COUNTER.fetch_add(1, Ordering::Relaxed);
        let root = std::env::temp_dir().join(format!(
            "nexora-winstore-{tag}-{}-{unique}",
            std::process::id()
        ));
        let _ = std::fs::remove_dir_all(&root);
        std::fs::create_dir_all(&root).expect("create temp root");
        root
    }

    fn content_root(local: &Path, family: &str) -> PathBuf {
        local
            .join("Packages")
            .join(family)
            .join("LocalState")
            .join("games")
            .join("com.mojang")
    }

    #[test]
    fn returns_empty_when_local_app_data_is_missing() {
        let missing = std::env::temp_dir().join("nexora-winstore-does-not-exist");
        let _ = std::fs::remove_dir_all(&missing);
        assert!(discover_store_minecraft(&missing).is_empty());
    }

    #[test]
    fn discovers_retail_installation_with_content_flags() {
        let local = temp_root("retail");
        let root = content_root(&local, RETAIL_PACKAGE_FAMILY);
        std::fs::create_dir_all(root.join("minecraftWorlds")).unwrap();
        std::fs::create_dir_all(root.join("resource_packs")).unwrap();

        let found = discover_store_minecraft(&local);
        assert_eq!(found.len(), 1);
        let install = &found[0];
        assert_eq!(install.package_family, RETAIL_PACKAGE_FAMILY);
        assert_eq!(install.edition, StoreEdition::Retail);
        assert_eq!(install.content_root, root);
        assert!(install.has_worlds);
        assert!(install.has_resource_packs);
        assert!(!install.has_behavior_packs);
        assert_eq!(install.worlds_dir(), root.join("minecraftWorlds"));

        let _ = std::fs::remove_dir_all(&local);
    }

    #[test]
    fn discovers_preview_when_retail_is_absent() {
        let local = temp_root("preview");
        std::fs::create_dir_all(content_root(&local, PREVIEW_PACKAGE_FAMILY)).unwrap();

        let found = discover_store_minecraft(&local);
        assert_eq!(found.len(), 1);
        assert_eq!(found[0].edition, StoreEdition::Preview);
        assert_eq!(found[0].package_family, PREVIEW_PACKAGE_FAMILY);
        assert!(!found[0].has_worlds);

        let _ = std::fs::remove_dir_all(&local);
    }

    #[test]
    fn skips_package_without_content_root() {
        let local = temp_root("noroot");
        std::fs::create_dir_all(local.join("Packages").join(RETAIL_PACKAGE_FAMILY)).unwrap();

        assert!(discover_store_minecraft(&local).is_empty());

        let _ = std::fs::remove_dir_all(&local);
    }

    #[test]
    fn ignores_content_root_that_is_a_file() {
        let local = temp_root("file");
        let root = content_root(&local, RETAIL_PACKAGE_FAMILY);
        std::fs::create_dir_all(root.parent().unwrap()).unwrap();
        std::fs::write(&root, b"not a directory").unwrap();

        assert!(discover_store_minecraft(&local).is_empty());

        let _ = std::fs::remove_dir_all(&local);
    }

    #[test]
    fn lists_both_variants_in_stable_order() {
        let local = temp_root("both");
        std::fs::create_dir_all(content_root(&local, RETAIL_PACKAGE_FAMILY)).unwrap();
        std::fs::create_dir_all(content_root(&local, PREVIEW_PACKAGE_FAMILY)).unwrap();

        let found = discover_store_minecraft(&local);
        assert_eq!(found.len(), 2);
        assert_eq!(found[0].edition, StoreEdition::Retail);
        assert_eq!(found[1].edition, StoreEdition::Preview);

        let _ = std::fs::remove_dir_all(&local);
    }
}
