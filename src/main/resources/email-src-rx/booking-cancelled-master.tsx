/**
 * BOOKING_CANCELLED email — MASTER recipient (dark theme).
 *
 * Backend routing: BookingEmailSmsNotificationHandler.resolveRecipients sends
 * BOOKING_CANCELLED to the MASTER when `data.cancelledBy == CancelledBy.CLIENT`,
 * and to the CLIENT in all other cases (master/system cancelled). So the
 * master variant ALWAYS renders the "client cancelled" intro — we keep the
 * Show/Hide tree for forward-compat in case the routing ever expands, but
 * in production only `bookingCancelled.intro.client` should ever fire here.
 *
 * The light-theme client variant lives in `booking-cancelled.tsx`.
 */
import type { ReactNode } from 'react';
import { I18n, Show, Var } from '@qleex/email-components/bridge';
import { LegalFooter } from '@qleex/email-components/components/LegalFooter';
import { Section, Text } from '@react-email/components';
import { LayoutMasterV2 } from './_local/LayoutMasterV2.js';
import { SmallCapsLabel } from './_local/SmallCapsLabel.js';
import { HeroHeading } from './_local/HeroHeading.js';
import { InfoCard, InfoRow } from './_local/InfoCard.js';
import { ButtonV2 } from './_local/ButtonV2.js';
import { spacingV2 } from './_local/tokensV2.js';

const subheadSectionStyle = {
  backgroundColor: '#0f0f14',
  padding: `0 ${spacingV2.cardPadding} 32px ${spacingV2.cardPadding}`,
  textAlign: 'center' as const,
} as const;

const subheadTextStyle = {
  margin: 0,
  fontFamily: "'Inter',sans-serif",
  fontSize: '15px',
  lineHeight: '22px',
  color: '#C7BCDD',
} as const;

const reasonSectionStyle = {
  backgroundColor: '#0f0f14',
  padding: `12px ${spacingV2.cardPadding} 4px ${spacingV2.cardPadding}`,
  textAlign: 'center' as const,
} as const;

const reasonTextStyle = {
  margin: 0,
  fontFamily: "'Inter',sans-serif",
  fontSize: '13px',
  lineHeight: '20px',
  color: '#9C8FB8',
} as const;

const ctaSectionStyle = {
  backgroundColor: '#0f0f14',
  padding: `24px ${spacingV2.cardPadding} 48px ${spacingV2.cardPadding}`,
  textAlign: 'center' as const,
} as const;

export default function BookingCancelledMaster(): ReactNode {
  return (
    <LayoutMasterV2 lang="ru">
      <SmallCapsLabel>
        <I18n k="bookingCancelled.smallCapsLabel" />
      </SmallCapsLabel>

      <HeroHeading>
        <I18n k="bookingCancelled.heading" />
      </HeroHeading>

      <Section style={subheadSectionStyle} className="qleex-card">
        <Text style={subheadTextStyle} className="qleex-text-secondary">
          <Show when="cancelledByClient">
            <I18n k="bookingCancelled.intro.client" />
          </Show>
          <Show when="cancelledByMaster">
            <I18n k="bookingCancelled.intro.master" />
          </Show>
          <Show when="cancelledBySystem">
            <I18n k="bookingCancelled.intro.system" />
          </Show>
          <Show when="cancelledByUnknown">
            <I18n k="bookingCancelled.intro.unknown" />
          </Show>
          <Show when="hasCancelReason">
            <I18n k="bookingCancelled.reasonLine" args={['cancelReason']} />
          </Show>
        </Text>
      </Section>

      <InfoCard>
        <InfoRow label={<I18n k="booking.service" />} value={<Var k="serviceName" />} />
        <InfoRow label={<I18n k="booking.when" />} value={<Var k="startsAt" />} last />
      </InfoCard>

      <Section style={reasonSectionStyle} className="qleex-card">
        <Text style={reasonTextStyle} className="qleex-mute">
          <Var k="cancelledByText" />
        </Text>
      </Section>

      <Section style={ctaSectionStyle} className="qleex-card">
        <ButtonV2
          href={'[[${ctaUrl}]]'}
          label={'[[${ctaLabel}]]'}
          mode="violet"
          width={240}
        />
      </Section>

      <LegalFooter />
    </LayoutMasterV2>
  );
}
