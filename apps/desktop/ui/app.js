const navButtons = [...document.querySelectorAll("[data-view]")];
const panels = [...document.querySelectorAll("[data-panel]")];
const pageTitle = document.querySelector("#page-title");
const platformLabel = document.querySelector("#platform-label");

const titles = {
  overview: "Overview",
  editions: "Editions",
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
