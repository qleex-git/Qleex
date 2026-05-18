/**
 * NEW_DEVICE_LOGIN email — ADR 0012 Wave 3.1c port of `new-device-login.mjml`.
 *
 * Security alert when a sign-in arrives from a device + IP combination not
 * seen before. Same recovery CTA shape as `password-changed`. Same
 * `TRANSACTIONAL_UNTRACKED` config-set + danger-pink CTA.
 *
 * Three detail rows in the accent card (vs password-changed's two and
 * account-locked's one): device, location, when. Rendering this trio
 * matters for the user's confidence judgment about whether they
 * recognise the sign-in.
 *
 * Thymeleaf model:
 *   subject, previewText, heading, intro     — i18n / Kotlin-composed
 *   deviceLabel                               — "Safari · iOS 17"
 *   locationLabel                             — "Москва, Россия"
 *   signInAt                                  — formatted timestamp
 *   ctaUrl, ctaLabel                          — account-recovery
 *   reasonForReceipt, manageUrl, …            — footer-common
 */
import { Section, Text } from '@react-email/components';
import type { ReactNode } from 'react';
import { I18n, TH, Var } from '@qleex/email-components/bridge';
import { Button } from '@qleex/email-components/components/Button';
import { Header } from '@qleex/email-components/components/Header';
import { Layout } from '@qleex/email-components/components/Layout';
import { LegalFooter } from '@qleex/email-components/components/LegalFooter';
import { colors, layout } from '@qleex/email-components/tokens';

const cardStyle = { backgroundColor: colors.surfaceCard, padding: layout.cardPadding } as const;
const cardSlimStyle = {
  backgroundColor: colors.surfaceCard,
  padding: `0 ${layout.cardPadding} 8px ${layout.cardPadding}`,
} as const;
const cardBottomStyle = {
  backgroundColor: colors.surfaceCard,
  padding: `16px ${layout.cardPadding} 32px ${layout.cardPadding}`,
} as const;
const headingStyle = {
  color: colors.dark,
  fontSize: '22px',
  lineHeight: '30px',
  fontWeight: 600,
  margin: '0 0 8px 0',
  fontFamily: "'Lora', Georgia, 'Times New Roman', serif",
} as const;
const introStyle = {
  color: colors.textSecondary,
  fontSize: '15px',
  lineHeight: '22px',
  margin: '0 0 16px 0',
} as const;
const accentBoxStyle = {
  backgroundColor: colors.surfaceAccent,
  borderRadius: '14px',
  padding: '20px',
} as const;
const detailLabelStyle = {
  color: colors.textMuted,
  fontSize: '13px',
  lineHeight: '18px',
  margin: '0 0 4px 0',
} as const;
const detailValueStyle = {
  color: colors.textMutedHover,
  fontSize: '14px',
  lineHeight: '20px',
  margin: '0 0 12px 0',
} as const;
const detailValueEndStyle = { ...detailValueStyle, margin: 0 } as const;


export default function NewDeviceLogin(): ReactNode {
  return (
    <Layout lang="ru">
      <Header />

      <Section style={cardStyle} className="qleex-card">
        <Text style={headingStyle} className="qleex-display qleex-text">
          <Var k="heading" />
        </Text>
        <Text style={introStyle} className="qleex-text-secondary">
          <Var k="intro" />
        </Text>
      </Section>

      <Section style={cardSlimStyle} className="qleex-card">
        <div style={accentBoxStyle}>
          <Text style={detailLabelStyle} className="qleex-mute">
            <I18n k="security.device" />
          </Text>
          <Text style={detailValueStyle} className="qleex-text-secondary">
            <Var k="deviceLabel" />
          </Text>
          <Text style={detailLabelStyle} className="qleex-mute">
            <I18n k="security.location" />
          </Text>
          <Text style={detailValueStyle} className="qleex-text-secondary">
            <Var k="locationLabel" />
          </Text>
          <Text style={detailLabelStyle} className="qleex-mute">
            <I18n k="security.when" />
          </Text>
          <Text style={detailValueEndStyle} className="qleex-text-secondary">
            <Var k="signInAt" />
          </Text>
        </div>
      </Section>

      <Section style={cardBottomStyle} className="qleex-card">
        <Button
          href={TH.attr('ctaUrl')}
          label={`[[\${ctaLabel}]]`}
          width={240}
          bgColor={colors.dangerPink}
        />
      </Section>

      <LegalFooter />
    </Layout>
  );
}
