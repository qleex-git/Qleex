/**
 * ACCOUNT_LOCKED email — ADR 0012 Wave 3.1b port of `account-locked.mjml`.
 *
 * Security alert sent the moment a staff account hits the failed-login
 * threshold and gets temporarily locked. Mirrors `password-changed` shape:
 * `TRANSACTIONAL_UNTRACKED` config-set (hardcoded in `LifecycleEmailService`),
 * sync send, danger-pink CTA.
 *
 * **Anti-calibration constraint** (preserved from MJML): the email does NOT
 * carry the failed-attempt count or remaining-attempt budget. That would
 * help an attacker calibrate the lockout policy via crafted brute-force
 * timing. We surface only the unlock time + a recovery CTA. If a future
 * security audit asks to surface more, route through the security team.
 *
 * Thymeleaf model:
 *   subject, previewText, heading, intro     — i18n / Kotlin-composed
 *   lockedUntil                               — formatted timestamp
 *   ctaUrl, ctaLabel                          — password-reset flow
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
const detailValueEndStyle = {
  color: colors.textMutedHover,
  fontSize: '14px',
  lineHeight: '20px',
  margin: 0,
} as const;


export default function AccountLocked(): ReactNode {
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
            <I18n k="security.unlockAt" />
          </Text>
          <Text style={detailValueEndStyle} className="qleex-text-secondary">
            <Var k="lockedUntil" />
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
