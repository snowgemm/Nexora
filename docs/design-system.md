# Nexora Android design system

## Visual direction

- Dark surfaces use deep navy; light surfaces use warm paper neutrals.
- Amber is the primary action color. Muted teal is the secondary accent.
- Do not use gradients, glass effects, blur, or ornamental backgrounds.
- Prefer clear hierarchy, consistent spacing, restrained borders and a small number of strong actions.
- Use vector icons, not emoji or text glyphs, for persistent navigation and action controls.

## Iconography

- Navigation icons use a consistent 24 dp line style and inherit Material color tint.
- Keep silhouettes distinct at 24 dp; avoid fine details that disappear at small sizes.
- Decorative icons have no content description; meaningful controls must expose an accessible label.

## Motion

- Navigation selection uses a subtle spring scale (1.0 to 1.08) alongside Material 3's selected indicator.
- Use short, purposeful transitions for state changes and operation feedback.
- Do not animate large layout regions continuously. Respect Android's system animation scale and reduced-motion preferences.
- Loading progress must communicate actual work, not simulate progress.

## Sound and haptics

- No navigation sounds or autoplay audio.
- Any future sound effects must be optional, muted by default, short, and limited to meaningful completion/error events.
- Respect system volume and vibration settings; never use haptics as the only feedback channel.

## Accessibility and performance

- Preserve Material 3 semantics and visible labels.
- Support font scaling, contrast, TalkBack and touch targets of at least 48 dp.
- Keep animations cheap: transform/alpha where possible; avoid repeated bitmap allocation and expensive recomposition.
- Profile on physical mid-range devices before increasing animation complexity.
