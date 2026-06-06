/**
 * EMAIL_CHANGE_ALERT email — v2k canonical motif (ported 2026-05-21).
 *
 * Security alert sent to the OLD email address the moment a swap is
 * confirmed on the new address. Provides a 24h revert CTA so an attacker
 * who briefly gained access can't permanently lock out the legitimate user.
 *
 * **CRITICAL**: maskedNewEmail only — NEVER full new address. Showing the
 * full new address would leak it to an attacker holding the old mailbox.
 *
 * Engine: TRANSACTIONAL_UNTRACKED (security category).
 *
 * Thymeleaf model:
 *   subject, previewText              — i18n-resolved upstream
 *   maskedNewEmail                    — "n***@example.com" (already masked!)
 *   revertExpiresAt                   — formatted "до 22 мая, 14:32"
 *   revertHelp (optional)             — fallback support note
 *   ctaUrl, ctaLabel                  — revert flow
 *   changePasswordUrl, blockDeviceUrl — "Not you?" links (NEW)
 *   reasonForReceipt, manageUrl, …    — footer-common
 */
import type { ReactNode } from 'react';
import { I18n, Show, Var } from '@qleex/email-components/bridge';
import { LegalFooter } from '@qleex/email-components/components/LegalFooter';
import { Section, Text } from '@react-email/components';
import { LayoutV2 } from './_local/LayoutV2.js';
import { SmallCapsLabel } from './_local/SmallCapsLabel.js';
import { HeroHeading } from './_local/HeroHeading.js';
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

export default function EmailChangeAlert(): ReactNode {
  return (
    <LayoutV2 lang="ru">
      <SmallCapsLabel>
        <I18n k="emailChangeAlert.smallCapsLabel" />
      </SmallCapsLabel>

      <HeroHeading>
        <I18n k="emailChangeAlert.heading" />
      </HeroHeading>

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
        title={<I18n k="emailChangeAlert.antiPhishingTitle" />}
        body={<I18n k="emailChangeAlert.antiPhishingBody" />}
      />

      <Show when="changePasswordUrl">
        <ActionLinks
          prompt={'[[#{emailChangeAlert.notYou}]]'}
          action1Label={'[[#{emailChangeAlert.changePassword}]]'}
          action1Href={'[[${changePasswordUrl}]]'}
          action2Label={'[[#{emailChangeAlert.blockDevice}]]'}
          action2Href={'[[${blockDeviceUrl}]]'}
        />
      </Show>

      <LegalFooter />
    </LayoutV2>
  );
}
