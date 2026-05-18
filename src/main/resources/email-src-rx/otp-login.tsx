/**
 * OTP_LOGIN email — ADR 0012 Phase 1.4a pilot port of `otp-login.mjml`.
 *
 * Recipient: end user requesting a sign-in code.
 *
 * Thymeleaf model (set by OtpEmailService.send):
 *   subject, previewText        — i18n-resolved by EmailTemplateRenderer
 *   code                        — the 6-digit OTP (validated upstream)
 *   ttlText                     — locale-aware validity-window text
 *   reasonForReceipt            — auto-injected (PurposeCategory.OTP)
 *   manageUrl, manageLabel      — preferences URL + localised label
 *   legalEntity{Name,Inn,Ogrn,Address}  — from app.legal.* env
 *   supportEmail, privacyUrl, termsUrl  — from AppUrlProperties
 *
 * Engine selection: this template hardcodes TRANSACTIONAL_UNTRACKED in
 * OtpEmailService — open/click tracking on a security email would leak a
 * per-recipient sign-in trail to the Postbox dashboard regardless of the
 * user's ANALYTICS consent. The engine flag (mjml vs react_email) does
 * NOT change that decision; the analytics gate sits outside the template
 * engine.
 */
import { Section, Text } from '@react-email/components';
import type { ReactNode } from 'react';
import { I18n, Var } from '@qleex/email-components/bridge';
import { Header } from '@qleex/email-components/components/Header';
import { Layout } from '@qleex/email-components/components/Layout';
import { LegalFooter } from '@qleex/email-components/components/LegalFooter';
import { colors, layout } from '@qleex/email-components/tokens';

const cardStyle = {
  backgroundColor: colors.surfaceCard,
  padding: layout.cardPadding,
} as const;

const cardNoBottom = {
  backgroundColor: colors.surfaceCard,
  padding: `0 ${layout.cardPadding} 24px ${layout.cardPadding}`,
} as const;

const cardEndStyle = {
  backgroundColor: colors.surfaceCard,
  padding: `0 ${layout.cardPadding} 32px ${layout.cardPadding}`,
} as const;

const headingStyle = {
  color: colors.dark,
  fontSize: '24px',
  lineHeight: '32px',
  fontWeight: 600,
  margin: '0 0 8px 0',
  fontFamily: "'Lora', Georgia, 'Times New Roman', serif",
} as const;

const introStyle = {
  color: colors.textSecondary,
  fontSize: '15px',
  lineHeight: '22px',
  margin: '0 0 24px 0',
} as const;

const codeBoxStyle = {
  backgroundColor: colors.surfaceAccent,
  borderRadius: '14px',
  padding: '20px',
  textAlign: 'center' as const,
} as const;

const codeTextStyle = {
  color: colors.dark,
  fontSize: '40px',
  lineHeight: '52px',
  fontWeight: 700,
  letterSpacing: '12px',
  margin: 0,
  textAlign: 'center' as const,
} as const;

const muteStyle = {
  color: colors.textMuted,
  fontSize: '13px',
  lineHeight: '20px',
  margin: 0,
} as const;

export default function OtpLogin(): ReactNode {
  return (
    <Layout lang="ru">
      <Header />
      <Section style={cardStyle} className="qleex-card">
        <Text style={headingStyle} className="qleex-display qleex-text">
          <I18n k="otpLogin.heading" />
        </Text>
        <Text style={introStyle} className="qleex-text-secondary">
          <I18n k="otpLogin.intro" />
        </Text>
      </Section>

      <Section style={cardNoBottom} className="qleex-card">
        <div style={codeBoxStyle}>
          <Text style={codeTextStyle} className="qleex-text qleex-text-mso">
            <Var k="code" />
          </Text>
        </div>
      </Section>

      <Section style={cardEndStyle} className="qleex-card">
        <Text style={{ ...muteStyle, paddingBottom: '4px' }} className="qleex-mute">
          <Var k="ttlText" />
        </Text>
        <Text style={muteStyle} className="qleex-mute">
          <I18n k="otpLogin.didNotRequest" />
        </Text>
      </Section>

      <LegalFooter />
    </Layout>
  );
}
