/**
 * MAGIC_LINK_LOGIN email — ADR 0012 Wave 3.1d port of `magic-link-login.mjml`.
 *
 * Passwordless sign-in. Stand-alone signed link with TTL ~10 min. CTA
 * uses brand violet (this is a positive user action, not a security
 * alert). `TRANSACTIONAL_UNTRACKED` config-set hardcoded in
 * `LifecycleEmailService` — same reason as OTP: opening a sign-in email
 * is not a marketing data point.
 *
 * Layout differs from the security-alert trio: the CTA lives IN the
 * heading card (because pressing it IS the primary action, no extra
 * info needed first). A secondary card below shows requester context
 * (optional), TTL text, and the "didn't request" line.
 *
 * Thymeleaf model:
 *   subject, previewText, heading, intro     — i18n / Kotlin-composed
 *   ctaLabel + loginUrl (CTA)                 — signed link, 10-min TTL
 *   ttlText                                   — "Ссылка действует 10 мин"
 *   requesterContext (optional, Show-gated)   — "Safari · Москва"
 *   reasonForReceipt, manageUrl, …            — footer-common
 */
import { Hr, Section, Text } from '@react-email/components';
import type { ReactNode } from 'react';
import { I18n, Show, TH, Var } from '@qleex/email-components/bridge';
import { Button } from '@qleex/email-components/components/Button';
import { Header } from '@qleex/email-components/components/Header';
import { Layout } from '@qleex/email-components/components/Layout';
import { LegalFooter } from '@qleex/email-components/components/LegalFooter';
import { colors, layout } from '@qleex/email-components/tokens';

const cardStyle = { backgroundColor: colors.surfaceCard, padding: layout.cardPadding } as const;
const cardBottomStyle = {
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
const muteStyle = {
  color: colors.textMuted,
  fontSize: '13px',
  lineHeight: '20px',
  margin: '0 0 4px 0',
} as const;
const muteEndStyle = { ...muteStyle, margin: 0 } as const;
const dividerStyle = {
  borderTop: `1px solid ${colors.borderRest}`,
  margin: '0 0 12px 0',
} as const;

export default function MagicLinkLogin(): ReactNode {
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
        {/* Brand-violet CTA (default Button color) — passwordless sign-in is
            a routine positive action, not a danger signal. */}
        <Button href={TH.attr('loginUrl')} label={`[[\${ctaLabel}]]`} width={220} />
      </Section>

      <Section style={cardBottomStyle} className="qleex-card">
        <Hr style={dividerStyle} className="qleex-divider" />
        <Show when="requesterContext">
          <Text style={muteStyle} className="qleex-mute">
            <Var k="requesterContext" />
          </Text>
        </Show>
        <Text style={muteStyle} className="qleex-mute">
          <Var k="ttlText" />
        </Text>
        <Text style={muteEndStyle} className="qleex-mute">
          <I18n k="verify.didNotRequest" />
        </Text>
      </Section>

      <LegalFooter />
    </Layout>
  );
}
