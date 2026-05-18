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
  surfaceAccent: '#F5F0FF', // card-within-card highlight
  borderRest: '#F0ECF5',
  textSecondary: '#6B5F85',
  textMuted: '#6E6188',
  textMutedHover: '#4B3A6E',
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
