const navButtons = [...document.querySelectorAll("[data-view]")];
const panels = [...document.querySelectorAll("[data-panel]")];
const pageTitle = document.querySelector("#page-title");
const platformLabel = document.querySelector("#platform-label");

const titles = {
  overview: "Overview",
  editions: "Editions",
  library: "Library",
  build: "Build status",
  backups: "Backups",
};

function showView(view) {
  for (const panel of panels) {
    panel.hidden = panel.dataset.panel !== view;
  }

  for (const button of navButtons) {
    const active = button.dataset.view === view;
    button.classList.toggle("is-active", active);
    if (active) {
      button.setAttribute("aria-current", "page");
    } else {
      button.removeAttribute("aria-current");
    }
  }

  pageTitle.textContent = titles[view] ?? titles.overview;
  document.title = `${pageTitle.textContent} · Nexora`;
}

for (const button of navButtons) {
  button.addEventListener("click", () => showView(button.dataset.view));
}

const userAgent = navigator.userAgent.toLowerCase();
if (userAgent.includes("windows")) {
  platformLabel.textContent = "WINDOWS";
} else if (userAgent.includes("linux")) {
  platformLabel.textContent = "LINUX";
} else {
  platformLabel.textContent = "DESKTOP";
}

const invoke = window.__TAURI__?.core?.invoke;
const actionButtons = [
  document.querySelector("#create-backup"),
  document.querySelector("#verify-backup"),
  document.querySelector("#preview-restore"),
  document.querySelector("#confirm-restore"),
].filter(Boolean);
const operationStatus = document.querySelector("#operation-status");
const operationDetails = document.querySelector("#operation-details");
const feedbackIndicator = document.querySelector("#feedback-indicator");
const restorePreviewPanel = document.querySelector("#restore-preview");
const restorePreviewSummary = document.querySelector("#restore-preview-summary");
const confirmRestoreButton = document.querySelector("#confirm-restore");
const restoreFolderName = document.querySelector("#restore-folder-name");

let pendingRestore = null;

function setFeedback(message, details = "", kind = "info") {
  operationStatus.textContent = message;
  operationDetails.textContent = details;
  feedbackIndicator.dataset.state = kind;
  restorePreviewPanel.hidden = true;
  confirmRestoreButton.hidden = true;
}

function formatBytes(value) {
  if (!Number.isFinite(value) || value < 0) return "—";
  if (value < 1024) return `${value} B`;
  const units = ["KB", "MB", "GB", "TB"];
  let size = value;
  let unit = -1;
  do {
    size /= 1024;
    unit += 1;
  } while (size >= 1024 && unit < units.length - 1);
  return `${size.toFixed(size >= 10 ? 1 : 2)} ${units[unit]}`;
}

function formatFileCount(count) {
  return `${count.toLocaleString()} ${count === 1 ? "file" : "files"}`;
}

async function call(command, args = {}) {
  if (typeof invoke !== "function") {
    throw new Error("This feature is available in the Nexora desktop app, not in a regular browser tab.");
  }
  return invoke(command, args);
}

async function withBusyState(message, task) {
  actionButtons.forEach((button) => {
    button.disabled = true;
  });
  setFeedback(message, "The operation runs locally. Large folders may take some time.", "busy");

  try {
    await task();
  } catch (error) {
    pendingRestore = null;
    setFeedback("Operation failed", String(error), "error");
  } finally {
    actionButtons.forEach((button) => {
      button.disabled = false;
    });
  }
}

async function choosePath(command) {
  const selected = await call(command);
  return typeof selected === "string" && selected.length > 0 ? selected : null;
}

document.querySelector("#create-backup").addEventListener("click", () => {
  void withBusyState("Choose the source folder…", async () => {
    const sourceDirectory = await choosePath("pick_backup_source");
    if (!sourceDirectory) {
      setFeedback("Backup cancelled", "No source folder was selected.", "neutral");
      return;
    }

    setFeedback("Choose where to save the backup…", sourceDirectory, "busy");
    const archiveDestination = await choosePath("pick_backup_destination");
    if (!archiveDestination) {
      setFeedback("Backup cancelled", "No archive destination was selected.", "neutral");
      return;
    }

    setFeedback("Creating and verifying archive…", "Rust Core is reading the selected folder and writing a new ZIP archive.", "busy");
    const result = await call("create_backup", { sourceDirectory, archiveDestination });
    setFeedback(
      "Backup created",
      `${formatFileCount(result.fileCount)} · ${formatBytes(result.totalSizeBytes)} of source data · ${formatBytes(result.archiveSizeBytes)} archive\n${result.archivePath}`,
      "success",
    );
  });
});

document.querySelector("#verify-backup").addEventListener("click", () => {
  void withBusyState("Choose a Nexora backup archive…", async () => {
    const archivePath = await choosePath("pick_backup_archive");
    if (!archivePath) {
      setFeedback("Verification cancelled", "No archive was selected.", "neutral");
      return;
    }

    setFeedback("Verifying archive…", "Checking the manifest, entries, file sizes and SHA-256 digests.", "busy");
    const result = await call("verify_backup", { archivePath });
    setFeedback(
      "Backup verification passed",
      `Format v${result.formatVersion} · ${formatFileCount(result.fileCount)} · ${formatBytes(result.totalSizeBytes)} · ${formatBytes(result.archiveSizeBytes)} archive\n${archivePath}`,
      "success",
    );
  });
});

document.querySelector("#preview-restore").addEventListener("click", () => {
  void withBusyState("Choose the backup archive…", async () => {
    pendingRestore = null;
    const archivePath = await choosePath("pick_backup_archive");
    if (!archivePath) {
      setFeedback("Restore preview cancelled", "No archive was selected.", "neutral");
      return;
    }

    setFeedback("Choose a parent folder…", "The restored data will be placed in a new child folder.", "busy");
    const destinationParent = await choosePath("pick_restore_parent");
    if (!destinationParent) {
      setFeedback("Restore preview cancelled", "No destination parent was selected.", "neutral");
      return;
    }

    const destinationName = restoreFolderName.value;
    if (!destinationName.trim()) {
      throw new Error("Enter a name for the new restore folder.");
    }

    setFeedback("Checking restore destination…", "The archive is verified again and existing paths are inspected.", "busy");
    const preview = await call("plan_restore", {
      archivePath,
      destinationParent,
      destinationName,
    });

    pendingRestore = preview.canRestore
      ? { archivePath, destinationParent, destinationName }
      : null;
    setFeedback(
      preview.canRestore ? "Restore preview passed" : "Restore cannot proceed",
      preview.canRestore
        ? "Review the destination above, then explicitly confirm the restore."
        : `${preview.conflictCount} conflict(s). Nexora will not overwrite existing data.`,
      preview.canRestore ? "success" : "error",
    );
    restorePreviewPanel.hidden = false;
    restorePreviewSummary.textContent =
      `${formatFileCount(preview.fileCount)} · ${formatBytes(preview.totalSizeBytes)}\nDestination: ${preview.destinationPath}\n${preview.canRestore ? "Ready: new destination, no file conflicts." : "Blocked: destination already exists or contains conflicts. Choose a different folder name."}`;
    confirmRestoreButton.hidden = !preview.canRestore;
  });
});

confirmRestoreButton.addEventListener("click", () => {
  if (!pendingRestore) {
    setFeedback("Restore preview expired", "Run the preview again before restoring.", "error");
    return;
  }

  const request = pendingRestore;
  void withBusyState("Restoring into the new folder…", async () => {
    const result = await call("restore_backup", request);
    pendingRestore = null;
    setFeedback(
      "Restore completed",
      `${formatFileCount(result.fileCount)} · ${formatBytes(result.totalSizeBytes)} restored\n${result.destinationPath}`,
      "success",
    );
  });
});

/* Installation registry (Library view) */
const profileList = document.querySelector("#profile-list");
const profileEmpty = document.querySelector("#profile-empty");
const profileForm = document.querySelector("#profile-form");
const profileFormTitle = document.querySelector("#profile-form-title");
const profileIdField = document.querySelector("#profile-id");
const profileNameField = document.querySelector("#profile-name");
const profileEditionField = document.querySelector("#profile-edition");
const profilePlatformField = document.querySelector("#profile-platform");
const profileVersionField = document.querySelector("#profile-version");
const profileReadinessField = document.querySelector("#profile-readiness");
const profileProviderField = document.querySelector("#profile-provider");
const profileLocationField = document.querySelector("#profile-location");
const saveProfileButton = document.querySelector("#save-profile");
const deleteProfileButton = document.querySelector("#delete-profile");
const newProfileButton = document.querySelector("#new-profile");
const refreshProfilesButton = document.querySelector("#refresh-profiles");
const libraryStatus = document.querySelector("#library-status");
const libraryDetails = document.querySelector("#library-details");
const libraryIndicator = document.querySelector("#library-indicator");

const readinessLabels = {
  ready: "READY",
  needs_storage_permission: "NEEDS STORAGE",
  metadata_incomplete: "INCOMPLETE",
  unsupported: "UNSUPPORTED",
};

let profiles = [];
let editingProfileId = null;
let libraryBusy = false;

function setLibraryFeedback(message, details = "", kind = "info") {
  libraryStatus.textContent = message;
  libraryDetails.textContent = details;
  libraryIndicator.dataset.state = kind;
}

function truncate(value, maxLength) {
  if (typeof value !== "string") return "";
  if (value.length <= maxLength) return value;
  return `${value.slice(0, Math.max(0, maxLength - 1))}…`;
}

function resetProfileForm() {
  editingProfileId = null;
  deleteProfileButton.hidden = true;
  deleteProfileButton.textContent = "Delete";
  deleteProfileButton.dataset.armed = "false";
  profileFormTitle.textContent = "Add profile";
  profileIdField.value = "";
  profileNameField.value = "";
  profileEditionField.value = "java";
  profilePlatformField.value = "windows";
  profileVersionField.value = "";
  profileReadinessField.value = "ready";
  profileProviderField.value = "";
  profileLocationField.value = "";
  profileIdField.disabled = false;
}

function fillProfileForm(profile) {
  editingProfileId = profile.id;
  deleteProfileButton.hidden = false;
  deleteProfileButton.textContent = "Delete";
  deleteProfileButton.dataset.armed = "false";
  profileFormTitle.textContent = "Edit profile";
  profileIdField.value = profile.id;
  profileNameField.value = profile.displayName;
  profileEditionField.value = profile.edition;
  profilePlatformField.value = profile.platform;
  profileVersionField.value = profile.version ?? "";
  profileReadinessField.value = profile.readiness;
  profileProviderField.value = profile.providerId;
  profileLocationField.value = profile.location ?? "";
  // Profile IDs are immutable; create a new profile instead of renaming one.
  profileIdField.disabled = true;
}

function renderProfiles() {
  profileList.textContent = "";
  profileEmpty.hidden = profiles.length > 0;

  for (const profile of profiles) {
    const row = document.createElement("button");
    row.type = "button";
    row.className = "profile-row";
    if (profile.id === editingProfileId) {
      row.classList.add("is-selected");
    }
    row.setAttribute("role", "listitem");

    const title = document.createElement("span");
    title.className = "profile-row-title";
    title.textContent = profile.displayName;

    const idLine = document.createElement("span");
    idLine.className = "profile-row-id";
    idLine.textContent = profile.id;

    const tags = document.createElement("span");
    tags.className = "profile-tags";
    const tagLabels = [
      profile.edition === "java" ? "JAVA" : "BEDROCK",
      String(profile.platform).toUpperCase(),
      readinessLabels[profile.readiness] ?? String(profile.readiness).toUpperCase(),
    ];
    for (const label of tagLabels) {
      const tag = document.createElement("span");
      tag.className = "state-tag state-planned";
      tag.textContent = label;
      tags.appendChild(tag);
    }

    const meta = document.createElement("span");
    meta.className = "profile-row-meta";
    const bits = [];
    if (profile.version) {
      bits.push(`Version ${profile.version}`);
    }
    bits.push(`Provider ${profile.providerId || "manual"}`);
    if (profile.location) {
      bits.push(`Location ${truncate(profile.location, 72)}`);
    }
    meta.textContent = bits.join(" · ");

    row.append(title, idLine, tags, meta);
    row.addEventListener("click", () => {
      fillProfileForm(profile);
      renderProfiles();
      setLibraryFeedback("Profile selected", `${profile.displayName} (${profile.id})`, "info");
    });
    profileList.appendChild(row);
  }
}

async function refreshProfiles({ silent = false } = {}) {
  if (!silent) {
    setLibraryFeedback("Loading profiles…", "Reading the local SQLite registry.", "busy");
  }
  profiles = await call("list_profiles");
  renderProfiles();
  if (!silent) {
    setLibraryFeedback(
      `${profiles.length} profile${profiles.length === 1 ? "" : "s"} registered`,
      "Registry metadata only. Nexora never opens game files from this screen.",
      "success",
    );
  }
}

function withLibraryBusy(message, task, done) {
  libraryBusy = true;
  saveProfileButton.disabled = true;
  deleteProfileButton.disabled = true;
  refreshProfilesButton.disabled = true;
  setLibraryFeedback(message, "", "busy");
  return task()
    .then(done)
    .catch((error) => setLibraryFeedback("Operation failed", String(error), "error"))
    .finally(() => {
      libraryBusy = false;
      saveProfileButton.disabled = false;
      deleteProfileButton.disabled = false;
      refreshProfilesButton.disabled = false;
    });
}

profileForm.addEventListener("submit", (event) => {
  event.preventDefault();
  if (libraryBusy) return;

  const profile = {
    id: profileIdField.value.trim(),
    edition: profileEditionField.value,
    platform: profilePlatformField.value,
    displayName: profileNameField.value.trim(),
    version: profileVersionField.value.trim() || null,
    readiness: profileReadinessField.value,
    providerId: profileProviderField.value.trim(),
    location: profileLocationField.value.trim() || null,
  };

  if (!profile.id || !profile.displayName) {
    setLibraryFeedback("Profile not saved", "Profile ID and display name are required.", "error");
    return;
  }

  withLibraryBusy(
    "Saving profile…",
    () => call("save_profile", { profile }),
    (saved) => {
      fillProfileForm(saved);
      return refreshProfiles({ silent: true }).then(() => {
        setLibraryFeedback(
          "Profile saved",
          `${saved.displayName} (${saved.id}) is stored in the local registry.`,
          "success",
        );
      });
    },
  );
});

deleteProfileButton.addEventListener("click", () => {
  if (!editingProfileId || libraryBusy) return;

  if (deleteProfileButton.dataset.armed !== "true") {
    deleteProfileButton.dataset.armed = "true";
    deleteProfileButton.textContent = "Confirm delete";
    setLibraryFeedback(
      "Confirm deletion",
      `Select “Confirm delete” again to remove ${editingProfileId} from the registry. Game files are never affected.`,
      "busy",
    );
    return;
  }

  const id = editingProfileId;
  withLibraryBusy(
    "Removing profile…",
    () => call("remove_profile", { id }),
    (removed) => {
      resetProfileForm();
      return refreshProfiles({ silent: true }).then(() => {
        setLibraryFeedback(
          removed ? "Profile removed" : "Profile not found",
          removed
            ? `${id} was removed from the local registry.`
            : `${id} no longer exists in the registry.`,
          removed ? "success" : "info",
        );
      });
    },
  );
});

newProfileButton.addEventListener("click", () => {
  if (libraryBusy) return;
  resetProfileForm();
  renderProfiles();
  setLibraryFeedback("New profile", "Enter an ID and display name, then save.", "info");
});

refreshProfilesButton.addEventListener("click", () => {
  if (libraryBusy) return;
  refreshProfiles().catch((error) =>
    setLibraryFeedback("Registry unavailable", String(error), "error"),
  );
});

refreshProfiles()
  .catch((error) => setLibraryFeedback("Registry unavailable", String(error), "error"));

// Windows Store discovery (Editions view)

const discoverWindowsButton = document.getElementById("discover-windows");
const windowsDiscoveryStatus = document.getElementById("windows-discovery-status");
const windowsDiscoveryList = document.getElementById("windows-discovery-list");

function setWindowsDiscoveryStatus(message) {
  windowsDiscoveryStatus.textContent = message;
}

function renderWindowsInstalls(installs) {
  const items = installs.map((install) => {
    const item = document.createElement("li");
    item.className = "discovery-item";

    const title = document.createElement("strong");
    title.textContent =
      install.edition === "preview" ? "Minecraft Preview" : "Minecraft for Windows";

    const family = document.createElement("span");
    family.className = "discovery-family";
    family.textContent = install.packageFamily;

    const path = document.createElement("span");
    path.className = "discovery-path";
    path.textContent = install.contentRoot;

    const flags = document.createElement("span");
    const present = [];
    if (install.hasWorlds) present.push("worlds");
    if (install.hasResourcePacks) present.push("resource packs");
    if (install.hasBehaviorPacks) present.push("behavior packs");
    flags.className = "discovery-flags";
    flags.textContent = present.length
      ? `Content folders present: ${present.join(", ")}`
      : "No standard content folders yet";

    item.append(title, family, path, flags);
    return item;
  });
  windowsDiscoveryList.replaceChildren(...items);
}

discoverWindowsButton.addEventListener("click", () => {
  setWindowsDiscoveryStatus("Scanning the local package directory…");
  renderWindowsInstalls([]);
  call("discover_windows_minecraft")
    .then((result) => {
      if (!result.onWindows) {
        setWindowsDiscoveryStatus(
          "Store discovery runs on Windows builds; this build targets another platform.",
        );
        return;
      }
      if (!result.localAppDataFound) {
        setWindowsDiscoveryStatus(
          "%LOCALAPPDATA% is not available, so there was nothing to scan.",
        );
        return;
      }
      if (!result.installs.length) {
        setWindowsDiscoveryStatus(
          "No Microsoft Store Minecraft installation found. This scan checks package paths only — it does not verify licensing or other editions.",
        );
        return;
      }
      const count = result.installs.length;
      setWindowsDiscoveryStatus(
        `${count} Microsoft Store installation${count === 1 ? "" : "s"} found. Paths only — launch hand-off is not verified by this scan.`,
      );
      renderWindowsInstalls(result.installs);
    })
    .catch((error) => {
      setWindowsDiscoveryStatus(`Discovery failed: ${String(error)}`);
    });
});
