/**
 * PASSWORD_CHANGED email — ADR 0012 Wave 3.1a port of `password-changed.mjml`.
 *
 * Security alert sent immediately after a password change so the account
 * owner is notified even if the change was malicious. The "wasn't me" CTA
 * links to account-recovery which kills all sessions + forces a fresh
 * password reset. CTA uses the danger-pink colour (`#B91D6E`) to
 * distinguish from routine brand-violet CTAs.
 *
 * Thymeleaf model:
 *   subject, previewText, heading, intro     — i18n / Kotlin-composed
 *   changedAt                                 — formatted timestamp
 *   requesterContext (optional, Show-gated)   — "Москва · Safari · ..."
 *   ctaUrl, ctaLabel                          — account-recovery flow
 *   reasonForReceipt, manageUrl, …            — footer-common
 *
 * Engine selection: `TRANSACTIONAL_UNTRACKED` hardcoded in
 * `LifecycleEmailService` (security category — opening this email is not
 * a marketing data point and tracking it would leak a per-user security
 * trail to the Postbox dashboard regardless of consent).
 */
import { Section, Text } from '@react-email/components';
import type { ReactNode } from 'react';
import { I18n, Show, TH, Var } from '@qleex/email-components/bridge';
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

// Danger-pink CTA — used across all security alerts to visually distinguish
// from routine brand-violet CTAs. Same colour as the MJML baseline.

export default function PasswordChanged(): ReactNode {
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
            <I18n k="security.when" />
          </Text>
          <Text style={detailValueStyle} className="qleex-text-secondary">
            <Var k="changedAt" />
          </Text>
          <Show when="requesterContext">
            <Text style={detailLabelStyle} className="qleex-mute">
              <I18n k="security.from" />
            </Text>
            <Text style={detailValueEndStyle} className="qleex-text-secondary">
              <Var k="requesterContext" />
            </Text>
          </Show>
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
