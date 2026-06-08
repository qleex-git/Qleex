/**
 * NEW_DEVICE_LOGIN email — v2k canonical motif (ported 2026-05-21).
 *
 * Security alert when a sign-in arrives from a device + IP combination not
 * seen before. Same shape as `password-changed` + `account-locked`:
 * TRANSACTIONAL_UNTRACKED, sync send, pink CTA for the recovery action.
 *
 * Three detail rows in the info card (device, location, when) — important
 * for the user's confidence judgment about whether they recognise the
 * sign-in.
 *
 * Thymeleaf model:
 *   subject, previewText             — i18n-resolved upstream
 *   deviceLabel                      — "Safari · iOS 17"
 *   locationLabel                    — "Москва, Россия"
 *   signInAt                         — formatted timestamp
 *   ctaUrl, ctaLabel                 — account-recovery flow
 *   accountEmail (optional, NEW)     — masked email
 *   changePasswordUrl, blockDeviceUrl — "Not you?" links (NEW)
 *   reasonForReceipt, manageUrl, …   — footer-common
 */
// MASTER variant of new-device-login (LayoutMasterV2 dark/gold). Reuses
// the newDeviceLogin.* security copy; routed by user.role==MASTER. 2026-06.
import type { ReactNode } from 'react';
import { Hide, I18n, Show, Var } from '@qleex/email-components/bridge';
import { LegalFooter } from '@qleex/email-components/components/LegalFooter';
import { Section, Text } from '@react-email/components';
import { LayoutMasterV2 } from './_local/LayoutMasterV2.js';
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

export default function NewDeviceLoginMaster(): ReactNode {
  return (
    <LayoutMasterV2 lang="ru">
      <SmallCapsLabel>
        <I18n k="newDeviceLogin.smallCapsLabel" />
      </SmallCapsLabel>

      <HeroHeading>
        <Show when="isUnfamiliarLocation">
          <I18n k="newDeviceLogin.heading.unfamiliarLocation" />
        </Show>
        <Hide when="isUnfamiliarLocation">
          <I18n k="newDeviceLogin.heading.newDevice" />
        </Hide>
      </HeroHeading>

      <Show when="accountEmail">
        <Section style={subheadSectionStyle} className="qleex-card">
          <Text style={subheadTextStyle} className="qleex-text-secondary">
            <I18n k="newDeviceLogin.forAccount" />{' '}
            <strong className="qleex-text-bright" style={subheadStrongStyle}>
              <Var k="accountEmail" />
            </strong>
          </Text>
        </Section>
      </Show>

      <InfoCard>
        <InfoRow label={<I18n k="security.device" />} value={<Var k="deviceLabel" />} />
        <InfoRow label={<I18n k="security.location" />} value={<Var k="locationLabel" />} />
        <InfoRow label={<I18n k="security.when" />} value={<Var k="signInAt" />} last />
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
        title={<I18n k="newDeviceLogin.antiPhishingTitle" />}
        body={<I18n k="newDeviceLogin.antiPhishingBody" />}
      />

      <Show when="changePasswordUrl">
        <ActionLinks
          prompt={'[[#{newDeviceLogin.notYou}]]'}
          action1Label={'[[#{newDeviceLogin.changePassword}]]'}
          action1Href={'[[${changePasswordUrl}]]'}
          action2Label={'[[#{newDeviceLogin.blockDevice}]]'}
          action2Href={'[[${blockDeviceUrl}]]'}
        />
      </Show>

      <LegalFooter />
    </LayoutMasterV2>
  );
}
