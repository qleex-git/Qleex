/**
 * BOOKING_RESCHEDULED email — MASTER recipient (dark theme).
 *
 * The light-theme client variant lives in `booking-rescheduled.tsx`.
 * Backend routing: NotificationContentBuilder.buildRescheduleEmail picks the
 * template based on RecipientRole (master.tsx vs the default).
 *
 * The master-only path means `bookingRescheduled.intro.master` is always the
 * intro that renders here. We keep `isClient` Show/Hide as a forward-compat
 * hook in case the routing logic changes, but in production only the master
 * branch should ever fire.
 */
import type { ReactNode } from 'react';
import { Hide, I18n, Show, Var } from '@qleex/email-components/bridge';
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

const wasSpanStyle = {
  textDecoration: 'line-through' as const,
  color: '#9C8FB8',
} as const;

const nowSpanStyle = {
  color: '#A78BFA', // brighter violet for dark-bg readability
  fontWeight: 600 as const,
} as const;

const ctaSectionStyle = {
  backgroundColor: '#0f0f14',
  padding: `24px ${spacingV2.cardPadding} 48px ${spacingV2.cardPadding}`,
  textAlign: 'center' as const,
} as const;

export default function BookingRescheduledMaster(): ReactNode {
  return (
    <LayoutMasterV2 lang="ru">
      <SmallCapsLabel>
        <I18n k="bookingRescheduled.smallCapsLabel" />
      </SmallCapsLabel>

      <HeroHeading>
        <I18n k="bookingRescheduled.heading" />
      </HeroHeading>

      <Section style={subheadSectionStyle} className="qleex-card">
        <Text style={subheadTextStyle} className="qleex-text-secondary">
          <Show when="isClient">
            <I18n k="bookingRescheduled.intro.client" args={['masterDisplayName']} />
          </Show>
          <Hide when="isClient">
            <I18n k="bookingRescheduled.intro.master" />
          </Hide>
        </Text>
      </Section>

      <InfoCard>
        <InfoRow label={<I18n k="booking.service" />} value={<Var k="serviceName" />} />
        <InfoRow
          label={<I18n k="reschedule.was" />}
          value={
            <span style={wasSpanStyle}>
              <Var k="oldStartsAt" />
            </span>
          }
        />
        <InfoRow
          label={<I18n k="reschedule.now" />}
          value={
            <span style={nowSpanStyle} className="qleex-action-link">
              <Var k="newStartsAt" />
            </span>
          }
          last
        />
      </InfoCard>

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
