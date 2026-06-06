/**
 * OTP_LOGIN email — v2k canonical motif (locked 2026-05-21 after user sign-off
 * on build/email-previews/otp-login__v2k.html). This template is the reference
 * implementation: all other security-emails (magic-link-login, new-device-login,
 * password-changed, email-change-{alert,verify}) should compose from the same
 * primitives in `_local/`. See `email-v2k-motif.md` in agent memory.
 *
 * Engine: TRANSACTIONAL_UNTRACKED (set by OtpEmailService.send). Open/click
 * tracking on a sign-in code email would leak a per-recipient sign-in trail
 * to the Postbox dashboard regardless of ANALYTICS consent.
 *
 * Thymeleaf model (set by OtpEmailService.send):
 *   subject, previewText                 — i18n-resolved upstream
 *                                          PREHEADER MUST CONTAIN CODE for
 *                                          iOS Mail QuickType autofill above
 *                                          keyboard. Pattern: "Код 634892.
 *                                          Действителен 5 минут."
 *   code                                 — the 6-digit OTP (validated upstream)
 *   ttlText                              — locale-aware validity-window text
 *   accountEmail            (NEW)        — masked email "a***@gmail.com"
 *   magicLinkUrl, magicLinkLabel (NEW)   — optional alternative login. If absent,
 *                                          magic-link CTA hidden.
 *   deviceLabel             (NEW)        — pre-formatted "iPhone · Москва · 14:32"
 *   changePasswordUrl, blockDeviceUrl (NEW)
 *   reasonForReceipt, manageUrl, manageLabel
 *   legalEntity{Name,Inn,Ogrn,Address}
 *   supportEmail, privacyUrl, termsUrl
 *
 * Backend follow-ups needed (tracked in `email-v2k-motif.md` roll-out):
 *   - OtpEmailService.send must put the code in previewText for iOS QuickType.
 *   - Subject line pattern: "{code} — код для входа в Qleex".
 *   - New Thymeleaf vars listed above.
 */
import type { ReactNode } from 'react';
import { I18n, Show, Var } from '@qleex/email-components/bridge';
import { LegalFooter } from '@qleex/email-components/components/LegalFooter';
import { LayoutV2 } from './_local/LayoutV2.js';
import { SmallCapsLabel } from './_local/SmallCapsLabel.js';
import { HeroHeading } from './_local/HeroHeading.js';
import { CodeFrame } from './_local/CodeFrame.js';
import { AntiPhishingBlock } from './_local/AntiPhishingBlock.js';
import { DeviceHint } from './_local/DeviceHint.js';
import { ActionLinks } from './_local/ActionLinks.js';
import { ButtonV2 } from './_local/ButtonV2.js';
import { Section, Text } from '@react-email/components';
import { colorsV2, spacingV2 } from './_local/tokensV2.js';

// — local subhead + caption styles (one-offs not yet promoted to primitives) —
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

export default function OtpLogin(): ReactNode {
  return (
    <LayoutV2 lang="ru">
      {/* Editorial small-caps gold label */}
      <SmallCapsLabel>
        <I18n k="otpLogin.smallCapsLabel" />
      </SmallCapsLabel>

      {/* Hero headline */}
      <HeroHeading>
        <I18n k="otpLogin.heading" />
      </HeroHeading>

      {/* Account email — masked, shown only if backend provides accountEmail */}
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

      {/* Gold-framed OTP code */}
      <CodeFrame>
        <Var k="code" />
      </CodeFrame>

      {/* Expiry */}
      <Section style={expirySectionStyle} className="qleex-card">
        <Text style={expiryTextStyle} className="qleex-mute">
          <Var k="ttlText" />
        </Text>
      </Section>

      {/* Magic-link CTA — alternative login (optional) */}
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

      {/* Anti-phishing trust callout */}
      <AntiPhishingBlock
        title={<I18n k="otpLogin.antiPhishingTitle" />}
        body={<I18n k="otpLogin.antiPhishingBody" />}
      />

      {/* Reassurance — "if you didn't request this, ignore" */}
      <Section style={reassuranceSectionStyle} className="qleex-card">
        <Text style={reassuranceTextStyle} className="qleex-mute">
          <I18n k="otpLogin.didNotRequest" />
        </Text>
      </Section>

      {/* Device hint — backend pre-formats "iPhone · Москва · 21 мая 2026, 14:32" */}
      <Show when="deviceLabel">
        <DeviceHint>
          <Var k="deviceLabel" />
        </DeviceHint>
      </Show>

      {/* Mercury-style "Not you?" action links */}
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
    </LayoutV2>
  );
}
