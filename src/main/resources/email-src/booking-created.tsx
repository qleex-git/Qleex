/**
 * BOOKING_CREATED email — v2k motif. Sent to MASTER when client books a slot
 * (pre-confirmation). Composes from primitives in `_local/`. See
 * `email-v2k-motif.md`.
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

export default function BookingCreated(): ReactNode {
  return (
    <LayoutMasterV2 lang="ru">
      <SmallCapsLabel>
        <I18n k="bookingCreated.smallCapsLabel" />
      </SmallCapsLabel>

      <HeroHeading>
        <I18n k="bookingCreated.heading" />
      </HeroHeading>

      <Section style={subheadSectionStyle} className="qleex-card">
        <Text style={subheadTextStyle} className="qleex-text-secondary">
          <I18n k="bookingCreated.intro" />
        </Text>
      </Section>

      <InfoCard>
        <InfoRow label={<I18n k="booking.service" />} value={<Var k="serviceName" />} />
        <InfoRow label={<I18n k="booking.client" />} value={<Var k="clientDisplayName" />} />
        <InfoRow label={<I18n k="booking.when" />} value={<Var k="startsAt" />} last />
      </InfoCard>

      <Show when="paymentsEnabled">
        <Section style={paymentNoteSectionStyle} className="qleex-card">
          <Text style={paymentNoteOnlineStyle}>
            <I18n k="booking.paymentNote.onlineMaster" />
          </Text>
        </Section>
      </Show>
      <Hide when="paymentsEnabled">
        <Section style={paymentNoteSectionStyle} className="qleex-card">
          <Text style={paymentNoteOffsiteStyle} className="qleex-text-secondary">
            <I18n k="booking.paymentNote.onsiteMaster" />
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
    </LayoutMasterV2>
  );
}
