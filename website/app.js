(() => {
  "use strict";

  const REPOSITORY = "snowgemm/Nexora";
  const CHANNELS = {
    stable: {
      tag: "stable",
      prerelease: false,
      assets: {
        arm64: "Nexora-Stable-arm64-v8a.apk",
        x64: "Nexora-Stable-x86_64.apk",
      },
    },
    nightly: {
      tag: "nightly",
      prerelease: true,
      assets: {
        arm64: "Nexora-Nightly-arm64-v8a.apk",
        x64: "Nexora-Nightly-x86_64.apk",
      },
    },
  };

  const releaseEndpoint = (tag) =>
    `https://api.github.com/repos/${REPOSITORY}/releases/tags/${encodeURIComponent(tag)}`;
  const releasePage = (tag) =>
    `https://github.com/${REPOSITORY}/releases/tag/${encodeURIComponent(tag)}`;

  function formatDate(value) {
    if (!value) return "Date unavailable";
    const date = new Date(value);
    if (Number.isNaN(date.getTime())) return "Date unavailable";
    return new Intl.DateTimeFormat(undefined, { dateStyle: "medium" }).format(date);
  }

  function setText(id, value) {
    const element = document.getElementById(id);
    if (element) element.textContent = value;
  }

  function setStatus(message, isError = false) {
    const element = document.getElementById("release-status");
    if (!element) return;
    element.textContent = message;
    element.dataset.state = isError ? "error" : "ready";
  }

  function setReleaseLinks(channel, release) {
    const links = document.querySelectorAll(`[data-release="${channel}"]`);
    const assets = new Map((release.assets || []).map((asset) => [asset.name, asset]));

    for (const link of links) {
      const asset = assets.get(link.dataset.asset);
      link.href = asset?.browser_download_url || release.html_url;
      if (asset?.browser_download_url) {
        link.setAttribute("aria-label", `Download ${asset.name}`);
      } else {
        link.setAttribute("aria-label", "Open GitHub release page");
      }
    }

    const checksum = assets.get("SHA256SUMS");
    const checksumLink = document.querySelector(`[data-checksums="${channel}"]`);
    if (checksumLink) {
      checksumLink.href = checksum?.browser_download_url || release.html_url;
      checksumLink.textContent = checksum ? "SHA256SUMS ↗" : "Checksums on release page ↗";
    }

    const releaseLink = document.querySelector(`[data-release-page="${channel}"]`);
    if (releaseLink) releaseLink.href = release.html_url || releasePage(CHANNELS[channel].tag);
  }

  async function loadChannel(channel) {
    const config = CHANNELS[channel];
    const response = await fetch(releaseEndpoint(config.tag), {
      headers: { Accept: "application/vnd.github+json" },
      cache: "no-store",
    });
    if (!response.ok) {
      throw new Error(response.status === 403 || response.status === 429
        ? "GitHub is rate-limiting release information."
        : `GitHub returned HTTP ${response.status}.`);
    }

    const release = await response.json();
    if (
      release.tag_name !== config.tag ||
      release.draft ||
      Boolean(release.prerelease) !== config.prerelease
    ) {
      throw new Error(`The ${channel} release metadata did not pass channel validation.`);
    }

    const assetNames = new Set((release.assets || []).map((asset) => asset.name));
    const hasArm64 = assetNames.has(config.assets.arm64);
    const hasX64 = assetNames.has(config.assets.x64);
    if (!hasArm64 || !hasX64) {
      throw new Error(`The ${channel} release is missing one or more APK architectures.`);
    }

    setReleaseLinks(channel, release);
    setText(`${channel}-version`, release.name || `Nexora ${channel}`);
    setText(`${channel}-date`, formatDate(release.published_at));

    const match = (release.body || "").match(/Android build commit:\s*([a-f0-9]{40})/i);
    setText(`${channel}-commit`, match ? `Build commit: ${match[1].slice(0, 7)}` : "Build commit: see release notes");
    return { channel, release };
  }

  async function boot() {
    const results = await Promise.allSettled(
      Object.keys(CHANNELS).map((channel) => loadChannel(channel)),
    );
    const failures = results
      .map((result, index) => ({ result, channel: Object.keys(CHANNELS)[index] }))
      .filter((entry) => entry.result.status === "rejected");

    if (failures.length === 0) {
      setStatus("Stable and Nightly release information is current. Verify the downloaded APK against SHA256SUMS before installation.");
    } else if (failures.length === 1) {
      setStatus(`${failures[0].channel} release details could not be loaded. Use the release page links; downloads are not blocked.`, true);
    } else {
      setStatus("GitHub release details could not be loaded. The direct release-page links remain available.", true);
    }
  }

  function setupMenu() {
    const button = document.querySelector(".menu-toggle");
    const menu = document.getElementById("site-nav");
    if (!button || !menu) return;

    const close = () => {
      menu.classList.remove("is-open");
      button.setAttribute("aria-expanded", "false");
      button.setAttribute("aria-label", "Open navigation");
    };

    button.addEventListener("click", () => {
      const open = button.getAttribute("aria-expanded") !== "true";
      menu.classList.toggle("is-open", open);
      button.setAttribute("aria-expanded", String(open));
      button.setAttribute("aria-label", open ? "Close navigation" : "Open navigation");
    });

    menu.querySelectorAll("a").forEach((link) => link.addEventListener("click", close));
    document.addEventListener("keydown", (event) => {
      if (event.key === "Escape") close();
    });
    document.addEventListener("click", (event) => {
      if (!menu.classList.contains("is-open")) return;
      if (!menu.contains(event.target) && !button.contains(event.target)) close();
    });
  }

  setupMenu();
  boot().catch(() => {
    setStatus("GitHub release information is temporarily unavailable. Open the release page to browse the current APKs and checksums.", true);
  });
})();
