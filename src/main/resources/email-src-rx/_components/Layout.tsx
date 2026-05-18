/**
 * Page-level wrapper for every Qleex email template (ADR 0012 Phase 1.2).
 *
 * Owns:
 *  - Html shell with lang attribute (sets recipient locale for screen readers
 *    AND for clients that select font fallbacks by locale).
 *  - Head with charset, viewport, color-scheme meta, RFC-3834-aware
 *    Auto-Submitted meta, dark-mode @media CSS, and the <title> hook the
 *    runtime renderer substitutes from MessageSource.
 *  - Inbox preview text (<Preview> renders to the canonical hidden-div).
 *  - 600 px container with the warm-white surface and a centered table
 *    layout that survives Outlook's Word renderer.
 *
 * Brand tokens come from `_lib/tokens.ts` — the single source of truth that
 * Phase 5 will extract into the shared `@qleex/email-components` package.
 */
import { Body, Container, Head, Preview } from '@react-email/components';
import type { ReactNode } from 'react';
import { colors, fonts, layout } from '../_lib/tokens';

interface LayoutProps {
  /** Recipient locale for the `lang` attribute. Defaults to `ru`. */
  lang?: 'ru' | 'en';
  /** Template children (header + cards + footer). */
  children: ReactNode;
}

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

const bodyStyle = {
  backgroundColor: colors.warmWhite,
  margin: 0,
  padding: 0,
  fontFamily: fonts.body,
} as const;

const containerStyle = {
  maxWidth: layout.emailWidth,
  margin: '0 auto',
  backgroundColor: colors.warmWhite,
} as const;

export function Layout({ lang = 'ru', children }: LayoutProps): ReactNode {
  // ADR 0012 — `lang` is the runtime locale, not a build-time constant.
  // <Html> doesn't expose props for custom attributes, so we hand-build the
  // outer shell. `data-th-lang` is a bridge alias the post-process converts
  // to `th:lang="${langTag}"`; the static `lang="ru"` is the fallback when
  // Thymeleaf isn't processing (e.g., raw inbox preview before substitution).
  // The renderer puts `langTag` into the model context via
  // ctx.setVariable("langTag", locale.toLanguageTag()).
  return (
    <html lang="ru" dir="ltr" {...({ 'data-th-lang': 'langTag' } as Record<string, string>)}>
      <Head>
        <meta charSet="UTF-8" />
        <meta name="viewport" content="width=device-width, initial-scale=1" />
        <meta name="color-scheme" content="light dark" />
        <meta name="supported-color-schemes" content="light dark" />
        {/* Template runtime substitutes [[${subject}]] via Thymeleaf. */}
        <title>{'[[${subject}]]'}</title>
        <style dangerouslySetInnerHTML={{ __html: darkModeCss }} />
      </Head>
      {/* Preheader hidden text — recipients see this snippet in their inbox
          preview pane before opening the message. Thymeleaf substitutes
          previewText at runtime. */}
      <Preview>{'[[${previewText}]]'}</Preview>
      <Body style={bodyStyle} className="qleex-bg">
        <Container style={containerStyle}>{children}</Container>
      </Body>
    </html>
  );
}
