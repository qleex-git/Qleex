/**
 * EMAIL_CHANGE_ALERT — ADMIN recipient (sent to OLD admin email).
 *
 * Security alert with 24h revert CTA. Etalon = otp-login-admin: LayoutSupportV2
 * + no HeroHeading. `maskedNewEmail` only — NEVER full new address (prevents
 * leaking it to an attacker holding the old mailbox).
 */
import type { ReactNode } from 'react';
import { I18n, Show, Var } from '@qleex/email-components/bridge';
import { LegalFooter } from '@qleex/email-components/components/LegalFooter';
import { Section, Text } from '@react-email/components';
import { LayoutSupportV2 } from './_local/LayoutSupportV2.js';
import { SmallCapsLabel } from './_local/SmallCapsLabel.js';
import { InfoCard, InfoRow } from './_local/InfoCard.js';
import { AntiPhishingBlock } from './_local/AntiPhishingBlock.js';
import { ActionLinks } from './_local/ActionLinks.js';
import { ButtonV2 } from './_local/ButtonV2.js';
import { colorsV2, spacingV2 } from './_local/tokensV2.js';

const ctaWrapperStyle = {
  backgroundColor: colorsV2.surfaceCard,
  padding: `8px ${spacingV2.cardPadding} 16px ${spacingV2.cardPadding}`,
  textAlign: 'center' as const,
} as const;

const expirySectionStyle = {
  backgroundColor: colorsV2.surfaceCard,
  padding: `0 ${spacingV2.cardPadding} 32px ${spacingV2.cardPadding}`,
  textAlign: 'center' as const,
} as const;

const expiryTextStyle = {
  margin: 0,
  fontFamily: "'Inter',sans-serif",
  fontSize: '13px',
  lineHeight: '20px',
  color: '#9C8FB8',
} as const;

export default function EmailChangeAlertSupport(): ReactNode {
  return (
    <LayoutSupportV2 lang="ru">
      <SmallCapsLabel paddingTop="24px" paddingBottom="16px">
        <I18n k="emailChangeAlertSupport.smallCapsLabel" />
      </SmallCapsLabel>

      <InfoCard>
        <InfoRow
          label={<I18n k="security.changedTo" />}
          value={<Var k="maskedNewEmail" />}
          last
        />
      </InfoCard>

      <Section style={ctaWrapperStyle} className="qleex-card">
        <ButtonV2
          href={'[[${ctaUrl}]]'}
          label={'[[${ctaLabel}]]'}
          mode="brick"
          width={280}
        />
      </Section>

      <Section style={expirySectionStyle} className="qleex-card">
        <Text style={expiryTextStyle} className="qleex-mute">
          <I18n k="security.revertExpiresValue" args={['revertExpiresAt']} />
        </Text>
      </Section>

      <AntiPhishingBlock
        title={<I18n k="emailChangeAlertSupport.antiPhishingTitle" />}
        body={<I18n k="emailChangeAlertSupport.antiPhishingBody" />}
      />

      <Show when="changePasswordUrl">
        <ActionLinks
          prompt={'[[#{emailChangeAlertSupport.notYou}]]'}
          action1Label={'[[#{emailChangeAlertSupport.changePassword}]]'}
          action1Href={'[[${changePasswordUrl}]]'}
          action2Label={'[[#{emailChangeAlertSupport.blockDevice}]]'}
          action2Href={'[[${blockDeviceUrl}]]'}
        />
      </Show>

      <LegalFooter />
    </LayoutSupportV2>
  );
}
