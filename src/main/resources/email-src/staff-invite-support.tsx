/**
 * STAFF_INVITE — SUPPORT recipient (support.qleex.com).
 *
 * Onboarding mail for a newly-invited SUPPORT member. Carries the confirm-email
 * link (CTA → confirmUrl) + a one-time temporary password (CodeFrame) that MUST
 * be changed on first login. Login is blocked until the email is confirmed.
 *
 * Etalon = otp-login-support (LayoutSupportV2 + violet button + CodeFrame).
 * Routed TRANSACTIONAL_UNTRACKED (sensitive — no click-tracking that would
 * rewrite the single-use confirm link). PurposeCategory = SECURITY.
 */
import type { ReactNode } from 'react';
import { I18n, Var } from '@qleex/email-components/bridge';
import { LegalFooter } from '@qleex/email-components/components/LegalFooter';
import { Section, Text } from '@react-email/components';
import { LayoutSupportV2 } from './_local/LayoutSupportV2.js';
import { SmallCapsLabel } from './_local/SmallCapsLabel.js';
import { InfoCard, InfoRow } from './_local/InfoCard.js';
import { CodeFrame } from './_local/CodeFrame.js';
import { AntiPhishingBlock } from './_local/AntiPhishingBlock.js';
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

const captionSectionStyle = {
  backgroundColor: colorsV2.surfaceCard,
  padding: `4px ${spacingV2.cardPadding} 24px ${spacingV2.cardPadding}`,
  textAlign: 'center' as const,
} as const;

const captionTextStyle = {
  margin: 0,
  fontFamily: "'Inter',sans-serif",
  fontSize: '13px',
  lineHeight: '20px',
  color: '#9C8FB8',
} as const;

const ctaSectionStyle = {
  backgroundColor: colorsV2.surfaceCard,
  padding: `8px ${spacingV2.cardPadding} 32px ${spacingV2.cardPadding}`,
  textAlign: 'center' as const,
} as const;

export default function StaffInviteSupport(): ReactNode {
  return (
    <LayoutSupportV2 lang="ru">
      <SmallCapsLabel paddingTop="24px" paddingBottom="16px">
        <I18n k="staffInvite.smallCapsLabel" />
      </SmallCapsLabel>

      <Section style={subheadSectionStyle} className="qleex-card">
        <Text style={subheadTextStyle} className="qleex-text-secondary">
          <I18n k="staffInviteSupport.intro" />
        </Text>
      </Section>

      <InfoCard>
        <InfoRow label={<I18n k="staffInvite.role" />} value={<Var k="targetRole" />} last />
      </InfoCard>

      <Section style={subheadSectionStyle} className="qleex-card">
        <Text style={subheadTextStyle} className="qleex-text-secondary">
          <I18n k="staffInvite.tempPasswordLabel" />
        </Text>
      </Section>

      <CodeFrame>
        <Var k="tempPassword" />
      </CodeFrame>

      <Section style={ctaSectionStyle} className="qleex-card">
        <ButtonV2
          href={'[[${confirmUrl}]]'}
          label={'[[${ctaLabel}]]'}
          mode="violet"
          width={260}
        />
      </Section>

      <Section style={captionSectionStyle} className="qleex-card">
        <Text style={captionTextStyle} className="qleex-mute">
          <I18n k="staffInvite.expiryNote" />
        </Text>
      </Section>

      <AntiPhishingBlock
        title={<I18n k="staffInvite.antiPhishingTitle" />}
        body={<I18n k="staffInvite.antiPhishingBody" />}
      />

      <LegalFooter />
    </LayoutSupportV2>
  );
}
