/**
 * Shared <head> meta tags + dark-mode CSS (ADR 0012 Phase 2.2).
 *
 * Extracted from Layout.tsx so future tweaks land in one place + future
 * templates that need <Head> customisation can compose around this block.
 *
 * Owns:
 *  - charset, viewport, color-scheme + supported-color-schemes meta
 *  - <title> with [[${subject}]] Thymeleaf hook
 *  - dark-mode CSS block in <style> (preserves @media queries for runtime
 *    locale switching by recipient's OS dark-mode preference)
 *
 * NOT owned here (emitted by @react-email/components' <Head> wrapper directly):
 *  - x-apple-disable-message-reformatting (Apple Mail layout-preservation meta)
 *  - Content-Type http-equiv (charset declaration via meta-http-equiv)
 *
 * The above two appear in the final HTML because <Head> from @react-email/components
 * injects them. Don't duplicate here.
 *
 * Render context: lives inside `<Head>` from @react-email/components, which
 * itself emits `<head>...</head>`. This component returns multiple sibling
 * elements wrapped in a Fragment — react-email handles that fine.
 */
import type { ReactNode } from 'react';
import { colors, fonts } from '../_lib/tokens';

// Dark-mode CSS template. Kept here (not imported from tokens.ts) so the
// styled-rules + brand-class hooks stay in one file — a Phase 4 audit can
// diff this against the MJML baseline's <style> block byte-for-byte.
const darkModeCss = `
  body { margin: 0; padding: 0; -webkit-text-size-adjust: 100%; }
  a { color: ${colors.violet}; text-decoration: underline; }
  .qleex-display { font-family: ${fonts.display}; font-weight: 600; }
  .qleex-mute { color: ${colors.textMuted}; font-size: 13px; line-height: 20px; }

  /* Dark-mode overrides — applied via class hooks on the relevant sections. */
  @media (prefers-color-scheme: dark) {
    .qleex-bg { background-color: ${colors.dark} !important; }
    .qleex-bg td { background-color: ${colors.dark} !important; }
    .qleex-card { background-color: #221b34 !important; }
    .qleex-card td { background-color: #221b34 !important; }
    .qleex-text { color: ${colors.warmWhite} !important; }
    .qleex-text-secondary { color: #C7BCDD !important; }
    .qleex-mute { color: #9C8FB8 !important; }
    .qleex-footer-bg { background-color: #15101F !important; }
    .qleex-footer-bg td { background-color: #15101F !important; }
    .qleex-divider { border-color: ${colors.textMutedHover} !important; }
  }

  /* Outlook collapses line-height without this directive. */
  .qleex-text-mso { mso-line-height-rule: exactly; }
`;

export function HeadMeta(): ReactNode {
  return (
    <>
      <meta charSet="UTF-8" />
      <meta name="viewport" content="width=device-width, initial-scale=1" />
      <meta name="color-scheme" content="light dark" />
      <meta name="supported-color-schemes" content="light dark" />
      {/* Template runtime substitutes [[${subject}]] via Thymeleaf. */}
      <title>{'[[${subject}]]'}</title>
      <style dangerouslySetInnerHTML={{ __html: darkModeCss }} />
    </>
  );
}
