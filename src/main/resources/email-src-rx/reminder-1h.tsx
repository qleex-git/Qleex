/**
 * REMINDER_1H email — ADR 0012 Phase 1.4c pilot.
 *
 * Sent ~1h before the booking start time. Tighter than reminder-24h; the
 * heading is rendered in brand violet to communicate immediacy.
 *
 * Thymeleaf model (set by BookingEmailSmsNotificationHandler):
 *   subject, previewText                — i18n-resolved
 *   heading, intro                      — server-side composed (Kotlin
 *                                          if-else on locale; no plural
 *                                          patterns today per
 *                                          docs/email-migration-baseline.md §5)
 *   serviceName                         — booking detail
 *   counterpartyLabel, counterpartyDisplayName
 *                                       — "Master: Анна" / "Client: Bob"
 *                                          depending on recipient role
 *   ctaUrl, ctaLabel                    — primary CTA
 *   reasonForReceipt, manageUrl, …      — footer-common (auto-injected)
 *
 * Pilot purpose: short body with mixed-role counterparty rendering,
 * violet-accent heading (matches the urgency), and the same CTA button
 * shape as booking-confirmed for cross-template visual consistency.
 */
import { Button, Section, Text } from '@react-email/components';
import type { ReactNode } from 'react';
import { TH, Var } from './_lib/thymeleaf-bridge';
import { Header } from './_components/Header';
import { Layout } from './_components/Layout';
import { LegalFooter } from './_components/LegalFooter';
import { colors, layout } from './_lib/tokens';

const cardStyle = {
  backgroundColor: colors.surfaceCard,
  padding: layout.cardPadding,
} as const;

const cardSlimStyle = {
  backgroundColor: colors.surfaceCard,
  padding: `0 ${layout.cardPadding} 8px ${layout.cardPadding}`,
} as const;

const cardBottomStyle = {
  backgroundColor: colors.surfaceCard,
  padding: `16px ${layout.cardPadding} 32px ${layout.cardPadding}`,
} as const;

const headingStyle = {
  color: colors.violet, // urgency cue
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

const serviceNameStyle = {
  color: colors.dark,
  fontSize: '15px',
  lineHeight: '22px',
  fontWeight: 600,
  margin: '0 0 4px 0',
} as const;

const counterpartyStyle = {
  color: colors.textMutedHover,
  fontSize: '14px',
  lineHeight: '20px',
  margin: 0,
} as const;

const buttonStyle = {
  backgroundColor: colors.violet,
  color: '#FFFFFF',
  fontWeight: 600,
  fontSize: '15px',
  borderRadius: '12px',
  padding: '14px 28px',
  textDecoration: 'none',
  display: 'inline-block',
} as const;

export default function Reminder1h(): ReactNode {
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
          <Text style={serviceNameStyle} className="qleex-text">
            <Var k="serviceName" />
          </Text>
          {/*
            Composed text node (label + ": " + var) — single inline string
            literal to avoid React's adjacent-sibling `<!-- -->` markers.
            See booking-confirmed.tsx for the rationale.
          */}
          <Text style={counterpartyStyle} className="qleex-text-secondary">
            {`[[\${counterpartyLabel}]]: [[\${counterpartyDisplayName}]]`}
          </Text>
        </div>
      </Section>

      <Section style={cardBottomStyle} className="qleex-card">
        <Button href={TH.attr('ctaUrl')} style={buttonStyle}>
          <Var k="ctaLabel" />
        </Button>
      </Section>

      <LegalFooter />
    </Layout>
  );
}
