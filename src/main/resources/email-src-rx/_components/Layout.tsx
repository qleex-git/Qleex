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
import { HeadMeta } from './HeadMeta';
import { colors, fonts, layout } from '../_lib/tokens';

interface LayoutProps {
  /** Recipient locale for the `lang` attribute. Defaults to `ru`. */
  lang?: 'ru' | 'en';
  /** Template children (header + cards + footer). */
  children: ReactNode;
}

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
        <HeadMeta />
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
