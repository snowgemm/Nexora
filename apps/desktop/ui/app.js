const navButtons = [...document.querySelectorAll("[data-view]")];
const panels = [...document.querySelectorAll("[data-panel]")];
const pageTitle = document.querySelector("#page-title");
const platformLabel = document.querySelector("#platform-label");

const titles = {
  overview: "Overview",
  editions: "Editions",
  build: "Build status",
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
