/**
 * PASSWORD_CHANGED email — v2k canonical motif (ported 2026-05-21).
 *
 * Security alert sent immediately after a password change so the account
 * owner is notified even if the change was malicious. The "wasn't me" CTA
 * links to account-recovery which kills all sessions + forces a fresh
 * password reset. Pink CTA distinguishes from routine brand-violet actions.
 *
 * Engine: TRANSACTIONAL_UNTRACKED (security category — opening this email
 * is not a marketing data point and tracking it would leak a per-user
 * security trail to Postbox regardless of consent).
 *
 * Thymeleaf model:
 *   subject, previewText                     — i18n-resolved upstream
 *   changedAt                                — formatted timestamp
 *   requesterContext (optional, Show-gated)  — "Москва · Safari · iOS 17"
 *   ctaUrl, ctaLabel                         — account-recovery flow
 *   accountEmail (optional, NEW)             — masked email
 *   changePasswordUrl, blockDeviceUrl (NEW)  — "Not you?" links
 *   reasonForReceipt, manageUrl, …           — footer-common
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

const subheadSectionStyle = {
  backgroundColor: colorsV2.surfaceCard,
  padding: `0 ${spacingV2.cardPadding} 24px ${spacingV2.cardPadding}`,
  textAlign: 'center' as const,
} as const;

const subheadTextStyle = {
  margin: 0,
  fontFamily: "'Inter',sans-serif",
  fontSize: '14px',
  lineHeight: '22px',
  color: '#6B5F85',
} as const;

const subheadStrongStyle = {
  color: colorsV2.dark,
  fontWeight: 600 as const,
} as const;

const ctaWrapperStyle = {
  backgroundColor: colorsV2.surfaceCard,
  padding: `8px ${spacingV2.cardPadding} 32px ${spacingV2.cardPadding}`,
  textAlign: 'center' as const,
} as const;

export default function PasswordChanged(): ReactNode {
  return (
    <LayoutV2 lang="ru">
      <SmallCapsLabel>
        <I18n k="passwordChanged.smallCapsLabel" />
      </SmallCapsLabel>

      <HeroHeading>
        <I18n k="passwordChanged.heading" />
      </HeroHeading>

      <Show when="accountEmail">
        <Section style={subheadSectionStyle} className="qleex-card">
          <Text style={subheadTextStyle} className="qleex-text-secondary">
            <I18n k="passwordChanged.forAccount" />{' '}
            <strong className="qleex-text-bright" style={subheadStrongStyle}>
              <Var k="accountEmail" />
            </strong>
          </Text>
        </Section>
      </Show>

      <InfoCard>
        <InfoRow label={<I18n k="security.when" />} value={<Var k="changedAt" />} />
        <Show when="requesterContext">
          <InfoRow
            label={<I18n k="security.from" />}
            value={<Var k="requesterContext" />}
            last
          />
        </Show>
      </InfoCard>

      <Section style={ctaWrapperStyle} className="qleex-card">
        <ButtonV2
          href={'[[${ctaUrl}]]'}
          label={'[[${ctaLabel}]]'}
          mode="brick"
          width={280}
        />
      </Section>

      <AntiPhishingBlock
        title={<I18n k="passwordChanged.antiPhishingTitle" />}
        body={<I18n k="passwordChanged.antiPhishingBody" />}
      />

      <Show when="changePasswordUrl">
        <ActionLinks
          prompt={'[[#{passwordChanged.notYou}]]'}
          action1Label={'[[#{passwordChanged.changePassword}]]'}
          action1Href={'[[${changePasswordUrl}]]'}
          action2Label={'[[#{passwordChanged.blockDevice}]]'}
          action2Href={'[[${blockDeviceUrl}]]'}
        />
      </Show>

      <LegalFooter />
    </LayoutV2>
  );
}
