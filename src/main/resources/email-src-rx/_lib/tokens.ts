/**
 * Brand tokens for the Qleex email design system (ADR 0012 Phase 1.2).
 *
 * Mirror of `qleex-web/src/app/globals.css:79-144` — the canonical brand
 * source. When that file changes, update here in lockstep. Phase 5 extracts
 * these into a shared `@qleex/email-components` package consumed by both
 * the backend (email) and the qleex-web frontend (web UI) so single-source-
 * of-truth becomes structural.
 *
 * Font stacks include Cyrillic-safe fallbacks (Outlook 2019 + Yandex Mail
 * default to Calibri / Helvetica respectively; Inter + Lora must downgrade
 * cleanly).
 */

export const colors = {
  violet: '#7C3AED', // primary CTA, links
  gold: '#D4AF37', // accent
  dark: '#1A1625', // primary text on light
  warmWhite: '#FAFAF8', // surface base
  surfaceCard: '#FFFFFF',
  surfaceFooter: '#F5F3FA',
  // Card-within-card accent backgrounds. The 4 shades carry semantic load —
  // see `_partials/`-style call sites for the mapping:
  //  - surfaceAccent: primary lavender — verification codes, OTP, primary
  //    booking confirmations (high-attention positive)
  //  - surfaceAccentAlt: secondary lavender — recurring/reassigned/abandoned/
  //    waitlist/daily-summary (low-attention informational)
  //  - surfaceAccentGold: warm cream — completion/celebration/review/tip/gift
  //    (positive milestone)
  //  - surfaceAccentPeach: peach — cancel/no-show/refund (cautionary, NOT
  //    an error — those use dangerPink below for the CTA itself)
  // Same values + semantics as the MJML baseline (see commit history of
  // src/main/resources/email-src/*.mjml).
  surfaceAccent: '#F5F0FF',
  surfaceAccentAlt: '#F7F4FB',
  surfaceAccentGold: '#FBF7EE',
  surfaceAccentPeach: '#FFF1EE',
  borderRest: '#F0ECF5',
  textSecondary: '#6B5F85',
  textMuted: '#6E6188',
  textMutedHover: '#4B3A6E',
  // Danger-pink CTA colour — overrides the violet button bgColor on
  // security-alert templates (account-locked, new-device-login,
  // password-changed). NOT the same as surfaceAccentPeach; this is the
  // saturated brand pink, used only on Button bgColor/textColor props.
  dangerPink: '#B91D6E',
} as const;

export const fonts = {
  body: "'Inter', -apple-system, BlinkMacSystemFont, 'Helvetica Neue', Helvetica, Arial, sans-serif",
  display: "'Lora', Georgia, 'Times New Roman', serif",
  // Outlook 2019/2021 Windows ignores web fonts and defaults to Calibri,
  // which has weak Cyrillic kerning. Force Arial via MSO conditional in
  // the layout component.
  msoFallback: 'Arial, sans-serif',
} as const;

export const layout = {
  emailWidth: '600px',
  cardPadding: '24px',
  sectionGap: '0',
} as const;
