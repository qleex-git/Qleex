/**
 * OTP_LOGIN — SUPPORT recipient (support.qleex.com).
 *
 * Routed by OtpEmailService based on the staff Origin/Host hint. The client
 * variant lives in `otp-login.tsx`, admin in `otp-login-admin.tsx`.
 *
 * Visual treatment matches support.qleex.com auth — warm white #FAFAF8 bg
 * with soft gold radial wash at top, plain "Qleex Support" wordmark +
 * "Панель поддержки" subtitle. Card content (CodeFrame, AntiPhishingBlock,
 * action links) identical to client/admin — staff care about the same
 * trust signals.
 *
 * Engine: TRANSACTIONAL_UNTRACKED (set by OtpEmailService.send).
 */
import type { ReactNode } from 'react';
import { I18n, Show, Var } from '@qleex/email-components/bridge';
import { LegalFooter } from '@qleex/email-components/components/LegalFooter';
import { LayoutSupportV2 } from './_local/LayoutSupportV2.js';
import { SmallCapsLabel } from './_local/SmallCapsLabel.js';
import { HeroHeading } from './_local/HeroHeading.js';
import { CodeFrame } from './_local/CodeFrame.js';
import { AntiPhishingBlock } from './_local/AntiPhishingBlock.js';
import { DeviceHint } from './_local/DeviceHint.js';
import { ActionLinks } from './_local/ActionLinks.js';
import { ButtonV2 } from './_local/ButtonV2.js';
import { Section, Text } from '@react-email/components';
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

const ctaWrapperStyle = {
  backgroundColor: colorsV2.surfaceCard,
  padding: `0 ${spacingV2.cardPadding} 16px ${spacingV2.cardPadding}`,
  textAlign: 'center' as const,
} as const;

const ctaCaptionStyle = {
  backgroundColor: colorsV2.surfaceCard,
  padding: `0 ${spacingV2.cardPadding} 40px ${spacingV2.cardPadding}`,
  textAlign: 'center' as const,
} as const;

const ctaCaptionTextStyle = {
  margin: 0,
  fontFamily: "'Inter',sans-serif",
  fontSize: '12px',
  lineHeight: '18px',
  color: '#9C8FB8',
} as const;

const reassuranceSectionStyle = {
  backgroundColor: colorsV2.surfaceCard,
  padding: `0 ${spacingV2.cardPadding} 16px ${spacingV2.cardPadding}`,
  textAlign: 'center' as const,
} as const;

const reassuranceTextStyle = {
  margin: 0,
  fontFamily: "'Inter',sans-serif",
  fontSize: '13px',
  lineHeight: '20px',
  color: '#6E6188',
} as const;

export default function OtpLoginSupport(): ReactNode {
  return (
    <LayoutSupportV2 lang="ru">
      <SmallCapsLabel>
        <I18n k="otpLogin.smallCapsLabel" />
      </SmallCapsLabel>

      <HeroHeading>
        <I18n k="otpLogin.heading" />
      </HeroHeading>

      <Show when="accountEmail">
        <Section style={subheadSectionStyle} className="qleex-card">
          <Text style={subheadTextStyle} className="qleex-text-secondary">
            <I18n k="otpLogin.forAccount" />{' '}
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

      <Show when="magicLinkUrl">
        <Section style={ctaWrapperStyle} className="qleex-card">
          <ButtonV2
            href={'[[${magicLinkUrl}]]'}
            label={'[[${magicLinkLabel}]]'}
            mode="violet"
            width={280}
          />
        </Section>
        <Section style={ctaCaptionStyle} className="qleex-card">
          <Text style={ctaCaptionTextStyle} className="qleex-mute">
            <I18n k="otpLogin.orEnterCode" />
          </Text>
        </Section>
      </Show>

      <AntiPhishingBlock
        title={<I18n k="otpLogin.antiPhishingTitle" />}
        body={<I18n k="otpLogin.antiPhishingBody" />}
      />

      <Section style={reassuranceSectionStyle} className="qleex-card">
        <Text style={reassuranceTextStyle} className="qleex-mute">
          <I18n k="otpLogin.didNotRequest" />
        </Text>
      </Section>

      <Show when="deviceLabel">
        <DeviceHint>
          <Var k="deviceLabel" />
        </DeviceHint>
      </Show>

      <Show when="changePasswordUrl">
        <ActionLinks
          prompt={'[[#{otpLogin.notYou}]]'}
          action1Label={'[[#{otpLogin.changePassword}]]'}
          action1Href={'[[${changePasswordUrl}]]'}
          action2Label={'[[#{otpLogin.blockDevice}]]'}
          action2Href={'[[${blockDeviceUrl}]]'}
        />
      </Show>

      <LegalFooter />
    </LayoutSupportV2>
  );
}
