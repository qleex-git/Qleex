/**
 * EMAIL_CHANGE_VERIFY — v2k canonical motif (ported 2026-05-21).
 *
 * OTP code email sent to the *new* email address before the swap. Recipient
 * enters the code in the app to confirm possession; only then does the
 * identity swap commit and the alert email fire to the OLD address.
 * Same OTP-code-frame as otp-login.
 *
 * Engine: TRANSACTIONAL_UNTRACKED (security category).
 *
 * Thymeleaf model:
 *   subject, previewText                — i18n-resolved upstream.
 *                                         previewText MUST contain the code in
 *                                         plain text for iOS Mail QuickType
 *                                         autofill (pattern: "Код XXXXXX.
 *                                         Действителен 10 минут.")
 *   code                                — 6-digit OTP
 *   ttlText                             — "Код действует 10 минут"
 *   accountEmail (optional)             — masked email being verified
 *   deviceLabel  (optional, NEW)        — pre-formatted device/location/time
 *   reasonForReceipt, manageUrl, …      — footer-common
 */
import type { ReactNode } from 'react';
import { I18n, Show, Var } from '@qleex/email-components/bridge';
import { LegalFooter } from '@qleex/email-components/components/LegalFooter';
import { Section, Text } from '@react-email/components';
import { LayoutV2 } from './_local/LayoutV2.js';
import { SmallCapsLabel } from './_local/SmallCapsLabel.js';
import { HeroHeading } from './_local/HeroHeading.js';
import { CodeFrame } from './_local/CodeFrame.js';
import { AntiPhishingBlock } from './_local/AntiPhishingBlock.js';
import { DeviceHint } from './_local/DeviceHint.js';
import { colorsV2, spacingV2 } from './_local/tokensV2.js';

const subheadSectionStyle = {
  backgroundColor: colorsV2.surfaceCard,
  padding: `0 ${spacingV2.cardPadding} 36px ${spacingV2.cardPadding}`,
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

const expirySectionStyle = {
  backgroundColor: colorsV2.surfaceCard,
  padding: `12px ${spacingV2.cardPadding} 32px ${spacingV2.cardPadding}`,
  textAlign: 'center' as const,
} as const;

const expiryTextStyle = {
  margin: 0,
  fontFamily: "'Inter',sans-serif",
  fontSize: '13px',
  lineHeight: '20px',
  color: '#9C8FB8',
} as const;

export default function EmailChangeVerify(): ReactNode {
  return (
    <LayoutV2 lang="ru">
      <SmallCapsLabel>
        <I18n k="emailChangeVerify.smallCapsLabel" />
      </SmallCapsLabel>

      <HeroHeading>
        <I18n k="emailChangeVerify.heading" />
      </HeroHeading>

      <Show when="accountEmail">
        <Section style={subheadSectionStyle} className="qleex-card">
          <Text style={subheadTextStyle} className="qleex-text-secondary">
            <I18n k="emailChangeVerify.forAccount" />{' '}
            <strong className="qleex-text-bright" style={subheadStrongStyle}>
              <Var k="accountEmail" />
            </strong>
          </Text>
        </Section>
      </Show>

      <CodeFrame>
        <Var k="code" />
      </CodeFrame>

      <Section style={expirySectionStyle} className="qleex-card">
        <Text style={expiryTextStyle} className="qleex-mute">
          <Var k="ttlText" />
        </Text>
      </Section>

      <AntiPhishingBlock
        title={<I18n k="emailChangeVerify.antiPhishingTitle" />}
        body={<I18n k="emailChangeVerify.antiPhishingBody" />}
      />

      <Show when="deviceLabel">
        <DeviceHint>
          <Var k="deviceLabel" />
        </DeviceHint>
      </Show>

      <LegalFooter />
    </LayoutV2>
  );
}
