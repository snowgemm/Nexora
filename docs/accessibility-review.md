# Accessibility and Keyboard/Controller Navigation Review

**Status:** static review of the shipped UI code (desktop shell, download website, Compose app) with findings recorded and cheap fixes applied. On-device TalkBack and automated axe/Lighthouse runs are follow-ups; they need a running app or emulator session.  
**Reviewed:** 2026-12-21.

## 1. Method

Source inspection of `apps/desktop/ui/*`, `website/*`, and the Compose sources under `apps/android/app/src/main/java/.../ui`. No screen-reader device session was performed as part of this review.

## 2. Desktop shell (Tauri)

Verified strengths:

- All interactive elements are native focusable controls (`button`, `input`, `select`, `a`); no div-based click handlers.
- Navigation exposes `aria-current="page"` on the active item and `aria-label="Main navigation"` on the nav landmark; decorative icons and orbit art are `aria-hidden`.
- Operation feedback regions use `aria-live="polite" aria-atomic="true"` (backups and library); profile selection is announced through the library feedback region rather than color alone.
- Form fields use explicit `<label for>` pairs; `:focus-visible` outlines exist on actions and fields; `prefers-reduced-motion` disables transitions.
- `<html lang="en">` is set; headings follow one `h1` per view with `h2` sections.

Fixes applied in this review:

| Change | Why |
|---|---|
| Skip-to-content link targeting `<main id="main-content" tabindex="-1">` | Keyboard users previously tabbed through the whole sidebar on every view |
| `document.title` now follows the active view | Screen readers announce the window title on navigation |
| `:focus-visible` outline for `.nav-item` | Navigation had only the UA default ring while other controls were styled |

Open findings:

| ID | Severity | Finding |
|---|---|---|
| A-D1 | Medium | No automated axe-core audit has been run against a packaged build (requires the running webview). |
| A-D2 | Low | Status dots (`status-dot`, `live-dot`) are decorative and adjacent text carries meaning, but no contrast measurement tooling has been run; verify WCAG AA for `#7f8fa5`-class muted text on `#151f30`. |
| A-D3 | Low | Controller/gamepad navigation is not applicable yet (no game runtime in the shell); revisit when the hosted Bedrock runtime ships on-screen controls. |

## 3. Download website

Verified strengths:

- `lang="en"`, descriptive `<title>`/`meta description`, `alt=""` on decorative marks and `alt="Nexora logo"` on the hero mark.
- `a:focus-visible` outline and `prefers-reduced-motion` handling in CSS; single `h1` with `h2` sections; landmark elements (`header`, `nav`, `main`, `footer`).

Open findings:

| ID | Severity | Finding |
|---|---|---|
| A-W1 | Low | `target="_blank"` links (GitHub) do not announce that a new tab opens; add a visually hidden "(opens in a new tab)" hint when the copy is next touched. |
| A-W2 | Low | No skip link; acceptable for a single-page site with a short header, revisit if sections grow. |

## 4. Android Compose app

Verified strengths:

- Material `NavigationBar` items carry text labels; Material exposes selected state to accessibility services.
- Every status color is paired with text (`CONNECTED` / `NOT CONNECTED`, `GRANTED` / `NOT GRANTED`, state tags); color alone never carries meaning.
- Decorative images use `contentDescription = null`; meaningful text is real `Text` composables (TalkBack-readable).
- Typography uses `sp` so system font scaling applies; controls are `Button`/`TextButton`/`OutlinedButton` with visible labels.

Open findings:

| ID | Severity | Finding |
|---|---|---|
| A-A1 | Medium | Async operation status (`operationStatus`, diagnostics status) changes are not announced: they need `Modifier.semantics { liveRegion = LiveRegionMode.Polite }` on the status texts so TalkBack users hear completion/failure without exploring the screen. |
| A-A2 | Low | `CircularProgressIndicator` has no accessibility progress semantics/announcement; pair busy states with a live-region text (most screens already change adjacent status text — verify per screen). |
| A-A3 | Low | No instrumented TalkBack traversal test; add one alongside the existing instrumentation suite (device/emulator gate). |
| A-A4 | Low | Verify minimum touch targets (48 dp) for `TextButton`-based actions such as "Open setup guide" on small screens with large fonts. |

## 5. Follow-ups (ordered)

1. A-A1: add polite live regions to operation/diagnostic status texts (small, code-reviewable change).
2. A-D1: run axe-core against a packaged desktop build and record results here.
3. A-A3/A-A4: on-device TalkBack pass together with the pending physical-device SAF validation work.
4. A-D2: contrast spot-check with a measurement tool; adjust muted tokens if any pair falls below 4.5:1 for body text.

## 6. Related documents

- [design-system.md](design-system.md) — tokens, motion and sound policy (reduced-motion compliance lives there).
- [troubleshooting.md](troubleshooting.md) — reporting UI problems.
