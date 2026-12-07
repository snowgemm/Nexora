# Nexora website

A dependency-free static download site for the Android-first Nexora Minecraft launcher project.

## Local preview

    python3 -m http.server 8080 --directory website

Open http://localhost:8080.

## Release data

The site reads the public GitHub Releases API for the exact `stable` and `nightly` tags. It validates the expected channel and checks that both ARM64 and x86_64 APK assets exist before presenting direct APK links. Each channel also links to its SHA256SUMS file and full release notes.

If GitHub's API is unavailable or rate-limited, the fixed release-page links remain available. The page does not attempt to download or install an APK automatically.

## Constraints

- No analytics, cookies, third-party fonts, external component library, build toolchain or backend.
- Responsive layout with a compact mobile navigation.
- Reduced-motion and keyboard-focus support.
- Product status is explicit: Bedrock tools currently available; Java Edition and desktop support are roadmap items.
- No Minecraft game files are included.

GitHub Pages deployment and static-site checks are defined in `.github/workflows/pages.yml`. Enable Settings → Pages → Build and deployment → Source: GitHub Actions if Pages is not enabled yet.
