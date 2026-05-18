/**
 * BOOKING_CONFIRMED email — ADR 0012 Phase 1.4b pilot.
 *
 * Recipient: client whose booking the master has just confirmed.
 *
 * Thymeleaf model (set by BookingEmailSmsNotificationHandler):
 *   subject, previewText                — i18n-resolved
 *   masterDisplayName, serviceName,
 *   startsAt (formatted with TZ)         — booking detail
 *   ctaUrl, ctaLabel                     — primary CTA
 *   paymentsEnabled (boolean)            — gates the payment-mode note
 *   reasonForReceipt, manageUrl, …       — footer-common (auto-injected)
 *
 * Pilot purpose: exercises Show/Hide bridges (Offline Settlement Mode
 * vs online payments conditional), table-card layout with inner accent
 * card, primary CTA Button, dotted i18n keys (booking.master,
 * booking.when, booking.paymentNote.online), and mixed text-node
 * compositions (`<I18n />: <Var />`).
 */
import { Section, Text } from '@react-email/components';
import type { ReactNode } from 'react';
import { Hide, I18n, Show, TH, Var } from '@qleex/email-components/bridge';
import { Button } from '@qleex/email-components/components/Button';
import { Header } from '@qleex/email-components/components/Header';
import { Layout } from '@qleex/email-components/components/Layout';
import { LegalFooter } from '@qleex/email-components/components/LegalFooter';
import { colors, layout } from '@qleex/email-components/tokens';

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

const serviceNameStyle = {
  color: colors.dark,
  fontSize: '15px',
  lineHeight: '22px',
  fontWeight: 600,
  margin: '0 0 8px 0',
} as const;

const detailLineStyle = {
  color: colors.textMutedHover,
  fontSize: '14px',
  lineHeight: '20px',
  margin: '0 0 4px 0',
} as const;

const detailLineEndStyle = {
  ...detailLineStyle,
  margin: 0,
} as const;

const paymentNoteOnline = {
  color: colors.violet,
  fontSize: '13px',
  lineHeight: '20px',
  margin: '8px 0 0 0',
} as const;

const paymentNoteOffline = {
  ...paymentNoteOnline,
  color: colors.textSecondary,
} as const;


export default function BookingConfirmed(): ReactNode {
  return (
    <Layout lang="ru">
      <Header />

      <Section style={cardStyle} className="qleex-card">
        <Text style={headingStyle} className="qleex-display qleex-text">
          <I18n k="bookingConfirmed.heading" />
        </Text>
        <Text style={introStyle} className="qleex-text-secondary">
          <I18n k="bookingConfirmed.intro" />
        </Text>
      </Section>

      <Section style={cardSlimStyle} className="qleex-card">
        <div style={accentBoxStyle}>
          <Text style={serviceNameStyle} className="qleex-text">
            <Var k="serviceName" />
          </Text>
          {/*
            Composed text node (i18n key + ": " + var) — uses an inline string
            literal to keep the entire content as ONE child of <Text>. Splitting
            into <I18n /> + ": " + <Var /> as adjacent children would have React
            insert `<!-- -->` hydration markers between them. Caught by
            code-reviewer pass on commit 5f28e14.
          */}
          <Text style={detailLineStyle} className="qleex-text-secondary">
            {`[[#{booking.master}]]: [[\${masterDisplayName}]]`}
          </Text>
          <Text style={detailLineEndStyle} className="qleex-text-secondary">
            {`[[#{booking.when}]]: [[\${startsAt}]]`}
          </Text>
          <Show when="paymentsEnabled">
            <Text style={paymentNoteOnline}>
              <I18n k="booking.paymentNote.online" />
            </Text>
          </Show>
          <Hide when="paymentsEnabled">
            <Text style={paymentNoteOffline}>
              <I18n k="booking.paymentNote.onsite" />
            </Text>
          </Hide>
        </div>
      </Section>

      <Section style={cardBottomStyle} className="qleex-card">
        {/*
          Shared Button — emits MSO conditional <v:roundrect> VML for Outlook
          2019 + modern <a> for everything else. Closes Phase 1 MEDIUM-5.
          Label passes through as a Var bridge expression so Thymeleaf
          substitutes at runtime.
        */}
        <Button href={TH.attr('ctaUrl')} label={`[[\${ctaLabel}]]`} width={220} />
      </Section>

      <LegalFooter />
    </Layout>
  );
}
