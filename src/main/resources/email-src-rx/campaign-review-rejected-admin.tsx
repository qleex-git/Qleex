/**
 * CAMPAIGN_REVIEW_REJECTED — admin-unique. Sent to the campaign creator
 * when another admin rejects their draft. Review notes carry the
 * specific reason so the author can iterate.
 * Etalon = otp-login-admin + brick CTA (action required).
 */
import type { ReactNode } from 'react';
import { I18n, Show, Var } from '@qleex/email-components/bridge';
import { LegalFooter } from '@qleex/email-components/components/LegalFooter';
import { Section, Text } from '@react-email/components';
import { LayoutAdminV2 } from './_local/LayoutAdminV2.js';
import { SmallCapsLabel } from './_local/SmallCapsLabel.js';
import { InfoCard, InfoRow } from './_local/InfoCard.js';
import { ButtonV2 } from './_local/ButtonV2.js';
import { colorsV2, spacingV2 } from './_local/tokensV2.js';

const subheadSectionStyle = {
  backgroundColor: colorsV2.surfaceCard,
  padding: `0 ${spacingV2.cardPadding} 24px ${spacingV2.cardPadding}`,
  textAlign: 'center' as const,
} as const;
const subheadTextStyle = {
  margin: 0,
  fontFamily: "'Inter',sans-serif",
  fontSize: '15px',
  lineHeight: '22px',
  color: '#6B5F85',
} as const;
const notesSectionStyle = {
  backgroundColor: colorsV2.surfaceCard,
  padding: `0 ${spacingV2.cardPadding} 16px ${spacingV2.cardPadding}`,
} as const;
const notesTextStyle = {
  margin: 0,
  fontFamily: "'Inter',sans-serif",
  fontSize: '14px',
  lineHeight: '22px',
  color: '#6E6188',
  fontStyle: 'italic' as const,
} as const;
const ctaSectionStyle = {
  backgroundColor: colorsV2.surfaceCard,
  padding: `16px ${spacingV2.cardPadding} 48px ${spacingV2.cardPadding}`,
  textAlign: 'center' as const,
} as const;

export default function CampaignReviewRejectedAdmin(): ReactNode {
  return (
    <LayoutAdminV2 lang="ru">
      <SmallCapsLabel paddingTop="24px" paddingBottom="16px">
        <I18n k="campaignReviewRejectedAdmin.smallCapsLabel" />
      </SmallCapsLabel>

      <Section style={subheadSectionStyle} className="qleex-card">
        <Text style={subheadTextStyle} className="qleex-text-secondary">
          <I18n k="campaignReviewRejectedAdmin.intro" args={['reviewerName']} />
        </Text>
      </Section>

      <InfoCard>
        <InfoRow label={<I18n k="campaignReview.title" />} value={<Var k="campaignTitle" />} />
        <InfoRow label={<I18n k="campaignReview.reviewedBy" />} value={<Var k="reviewerName" />} />
        <InfoRow label={<I18n k="security.when" />} value={<Var k="reviewedAt" />} last />
      </InfoCard>

      <Show when="reviewNotes">
        <Section style={notesSectionStyle} className="qleex-card">
          <Text style={notesTextStyle} className="qleex-mute">
            <I18n k="campaignReview.notesPrefix" />{' '}
            <Var k="reviewNotes" />
          </Text>
        </Section>
      </Show>

      <Section style={ctaSectionStyle} className="qleex-card">
        <ButtonV2 href={'[[${ctaUrl}]]'} label={'[[${ctaLabel}]]'} mode="brick" width={280} />
      </Section>

      <LegalFooter />
    </LayoutAdminV2>
  );
}
