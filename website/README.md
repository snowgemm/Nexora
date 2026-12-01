# Nexora website

Dependency-free static download site for GitHub Pages.

## Preview

    python3 -m http.server 8080 --directory website

Open http://localhost:8080.

The site reads Stable and Nightly GitHub Releases through the public REST API and resolves APK assets by exact filename. Release-page links remain usable if the API is unavailable or rate-limited. No analytics, cookies, external fonts, build toolchain or backend are required.

GitHub Pages deployment is defined in .github/workflows/pages.yml. Enable Settings → Pages → Build and deployment → Source: GitHub Actions if Pages is not enabled yet.
