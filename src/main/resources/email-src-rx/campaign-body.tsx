/**
 * CAMPAIGN-BODY — ADR 0012 Wave 3.4 port (§11.5 marketing).
 *
 * Operator-authored campaign body slotted into Qleex chrome. The bodyHtml
 * is sanitised at WRITE time by CampaignBodySanitizer (single source of
 * escape); the Raw bridge emits `[(${bodyHtml})]` so Thymeleaf renders
 * the cleaned HTML at send time.
 *
 * **Re-approval requirement** (Phase 3.4 plan): this template just shipped
 * 2026-05-17 through the §11.5 V56 two-operator approval flow on MJML.
 * The migrated rx version is functionally an edit; before Phase 3 cutover
 * activates REACT_EMAIL for this template, the email_campaigns row needs
 * fresh approved_by_user_id from a second operator on the migrated HTML.
 * Phase 3 cutover commit documents the approver IDs in its description.
 *
 * Model: subject, previewText, bodyHtml.
 */
import { Section } from '@react-email/components';
import type { ReactNode } from 'react';
import { Raw } from '@qleex/email-components/bridge';
import { Header } from '@qleex/email-components/components/Header';
import { Layout } from '@qleex/email-components/components/Layout';
import { LegalFooter } from '@qleex/email-components/components/LegalFooter';
import { colors, layout } from '@qleex/email-components/tokens';

const cardStyle = { backgroundColor: colors.surfaceCard, padding: layout.cardPadding } as const;
const bodyStyle = {
  color: colors.dark,
  fontSize: '15px',
  lineHeight: '22px',
  margin: 0,
} as const;

export default function CampaignBody(): ReactNode {
  return (
    <Layout lang="ru">
      <Header />
      <Section style={cardStyle} className="qleex-card">
        {/*
          Two reasons this is a `<div>` not a `<Text>` (which renders to `<p>`):

          1. The outer `qleex-text-secondary` class satisfies the
             EmailHeadDarkModeTest brand-class-hook contract — every template
             must carry every hook on at least one element so the dark-mode
             @media rules apply to something. Campaign-body is minimal
             (operator-authored bodyHtml is the only content) so there is no
             natural secondary-text element; the wrapping div is the
             least-invasive carrier.
          2. CampaignBodySanitizer uses jsoup `Safelist.basicWithImages()`,
             which allows block-level elements `<p>`, `<ul>`, `<ol>`, `<li>`,
             `<blockquote>`. HTML5 auto-closes the outer `<p>` at the first
             block child — so wrapping the substituted bodyHtml in `<Text>`
             (renders as `<p>`) would silently break rendering in every
             standards-compliant mail client. The inner `<div>` matches the
             MJML baseline's `<mj-text>` block context (`<td><div>`).
        */}
        <div style={bodyStyle} className="qleex-text-secondary qleex-text">
          <Raw k="bodyHtml" />
        </div>
      </Section>
      <LegalFooter />
    </Layout>
  );
}
