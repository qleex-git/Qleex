/**
 * CAMPAIGN-BODY email — v2k motif (§11.5 marketing).
 *
 * Operator-authored campaign body slotted into Qleex chrome. The bodyHtml
 * is sanitised at WRITE time by CampaignBodySanitizer (single source of
 * escape); the Raw bridge emits `[(${bodyHtml})]` so Thymeleaf renders
 * the cleaned HTML at send time.
 *
 * No SmallCapsLabel / HeroHeading from us — the operator's bodyHtml is the
 * content. We just wrap it in LayoutV2 chrome (wordmark + gradient bar +
 * legal footer).
 *
 * **Re-approval requirement** (Phase 3.4 plan): re-approval of operator's
 * existing campaigns may be required when this template's HTML shape
 * changes — bodyHtml renders unchanged but surrounding markup differs.
 * See `email-v2k-motif.md`.
 */
import type { ReactNode } from 'react';
import { Raw } from '@qleex/email-components/bridge';
import { LegalFooter } from '@qleex/email-components/components/LegalFooter';
import { Section } from '@react-email/components';
import { LayoutV2 } from './_local/LayoutV2.js';
import { colorsV2, spacingV2 } from './_local/tokensV2.js';

const bodyWrapperStyle = {
  backgroundColor: colorsV2.surfaceCard,
  padding: `32px ${spacingV2.cardPadding} 48px ${spacingV2.cardPadding}`,
} as const;

const bodyStyle = {
  color: colorsV2.dark,
  fontSize: '15px',
  lineHeight: '24px',
  margin: 0,
  fontFamily: "'Inter',sans-serif",
} as const;

export default function CampaignBody(): ReactNode {
  return (
    <LayoutV2 lang="ru">
      <Section style={bodyWrapperStyle} className="qleex-card">
        {/*
          `<div>` rather than `<Text>` (which renders to `<p>`) for two reasons:

          1. `qleex-text-secondary qleex-text-bright` class hooks satisfy the
             dark-mode @media rule contract — every template must carry the
             hooks on at least one element. Campaign-body is minimal so the
             wrapping div is the least-invasive carrier.
          2. CampaignBodySanitizer uses jsoup `Safelist.basicWithImages()`,
             which allows block-level `<p>`, `<ul>`, `<ol>`, `<li>`,
             `<blockquote>`. HTML5 auto-closes an outer `<p>` at the first
             block child, so wrapping bodyHtml in `<Text>` (renders as `<p>`)
             would silently break rendering. A `<div>` matches the MJML
             baseline's `<td><div>` context.
        */}
        <div style={bodyStyle} className="qleex-text-secondary qleex-text-bright">
          <Raw k="bodyHtml" />
        </div>
      </Section>
      <LegalFooter />
    </LayoutV2>
  );
}
