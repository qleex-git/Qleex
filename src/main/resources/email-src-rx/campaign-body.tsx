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
import { Section, Text } from '@react-email/components';
import type { ReactNode } from 'react';
import { Raw } from './_lib/thymeleaf-bridge';
import { Header } from './_components/Header';
import { Layout } from './_components/Layout';
import { LegalFooter } from './_components/LegalFooter';
import { colors, layout } from './_lib/tokens';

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
          The outer div carries `qleex-text-secondary` to satisfy
          EmailHeadDarkModeTest's contract that every template must have at
          least one element bearing each brand class hook (otherwise the
          dark-mode @media rule for `.qleex-text-secondary` applies to
          nothing). Campaign-body is minimal — operator-authored bodyHtml is
          the only content — so without this wrapper there is no natural
          secondary-text element. The inner Text overrides with `qleex-text`
          + an explicit inline color, so this is a no-op visually.
        */}
        <div className="qleex-text-secondary">
          <Text style={bodyStyle} className="qleex-text">
            <Raw k="bodyHtml" />
          </Text>
        </div>
      </Section>
      <LegalFooter />
    </Layout>
  );
}
