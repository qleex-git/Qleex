/**
 * BOOKING_CONFIRMED email — v2k motif. Archetype for booking-lifecycle
 * templates (booking-created, booking-cancelled, booking-completed,
 * booking-no-show, booking-reassigned, booking-rescheduled, reminder-1h/24h,
 * recurring-series-*). All compose from the same primitives in `_local/`.
 * See `email-v2k-motif.md` in agent memory.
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
 */
import type { ReactNode } from 'react';
import { Hide, I18n, Show, Var } from '@qleex/email-components/bridge';
import { LegalFooter } from '@qleex/email-components/components/LegalFooter';
import { Section, Text } from '@react-email/components';
import { LayoutV2 } from './_local/LayoutV2.js';
import { SmallCapsLabel } from './_local/SmallCapsLabel.js';
import { HeroHeading } from './_local/HeroHeading.js';
import { InfoCard, InfoRow } from './_local/InfoCard.js';
import { ButtonV2 } from './_local/ButtonV2.js';
import { colorsV2, spacingV2 } from './_local/tokensV2.js';

const subheadSectionStyle = {
  backgroundColor: colorsV2.surfaceCard,
  padding: `0 ${spacingV2.cardPadding} 32px ${spacingV2.cardPadding}`,
  textAlign: 'center' as const,
} as const;

const subheadTextStyle = {
  margin: 0,
  fontFamily: "'Inter',sans-serif",
  fontSize: '15px',
  lineHeight: '22px',
  color: '#6B5F85',
} as const;

const paymentNoteSectionStyle = {
  backgroundColor: colorsV2.surfaceCard,
  padding: `16px ${spacingV2.cardPadding} 8px ${spacingV2.cardPadding}`,
  textAlign: 'center' as const,
} as const;

const paymentNoteOnlineStyle = {
  margin: 0,
  fontFamily: "'Inter',sans-serif",
  fontSize: '13px',
  lineHeight: '20px',
  color: colorsV2.violet,
} as const;

const paymentNoteOffsiteStyle = {
  ...paymentNoteOnlineStyle,
  color: '#6B5F85',
} as const;

const ctaSectionStyle = {
  backgroundColor: colorsV2.surfaceCard,
  padding: `24px ${spacingV2.cardPadding} 48px ${spacingV2.cardPadding}`,
  textAlign: 'center' as const,
} as const;

export default function BookingConfirmed(): ReactNode {
  return (
    <LayoutV2 lang="ru">
      <SmallCapsLabel>
        <I18n k="bookingConfirmed.smallCapsLabel" />
      </SmallCapsLabel>

      <HeroHeading>
        <I18n k="bookingConfirmed.heading" />
      </HeroHeading>

      <Section style={subheadSectionStyle} className="qleex-card">
        <Text style={subheadTextStyle} className="qleex-text-secondary">
          <I18n k="bookingConfirmed.intro" />
        </Text>
      </Section>

      <InfoCard>
        <InfoRow label={<I18n k="booking.service" />} value={<Var k="serviceName" />} />
        <InfoRow label={<I18n k="booking.master" />} value={<Var k="masterDisplayName" />} />
        <InfoRow label={<I18n k="booking.when" />} value={<Var k="startsAt" />} last />
      </InfoCard>

      <Show when="paymentsEnabled">
        <Section style={paymentNoteSectionStyle} className="qleex-card">
          <Text style={paymentNoteOnlineStyle}>
            <I18n k="booking.paymentNote.online" />
          </Text>
        </Section>
      </Show>
      <Hide when="paymentsEnabled">
        <Section style={paymentNoteSectionStyle} className="qleex-card">
          <Text style={paymentNoteOffsiteStyle} className="qleex-text-secondary">
            <I18n k="booking.paymentNote.onsite" />
          </Text>
        </Section>
      </Hide>

      <Section style={ctaSectionStyle} className="qleex-card">
        <ButtonV2
          href={'[[${ctaUrl}]]'}
          label={'[[${ctaLabel}]]'}
          mode="violet"
          width={240}
        />
      </Section>

      <LegalFooter />
    </LayoutV2>
  );
}
