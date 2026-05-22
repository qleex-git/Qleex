/**
 * REMINDER_24H email — MASTER recipient (dark theme).
 *
 * Mirrors master.qleex.com /auth design treatment: dark body gradient, dark
 * card #0f0f14, white "Qleex" + gold "Master" pill wordmark, "Портал для
 * мастеров красоты" subtitle.
 *
 * The light-theme client variant lives in `reminder-24h.tsx`.
 * Backend routing happens in `NotificationContentBuilder.buildBookingEmail`:
 *   `template = if (role == RecipientRole.CLIENT) "reminder-24h" else "reminder-24h-master"`
 *
 * All other email-rendering invariants (8 compliance headers, i18n keys,
 * ANALYTICS consent gate, HMAC webhook contract) are inherited via
 * LayoutMasterV2 + LegalFooter + shared i18n message bundle.
 */
import type { ReactNode } from 'react';
import { I18n, Var } from '@qleex/email-components/bridge';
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
  color: '#C7BCDD', // = qleex-text-secondary on dark
} as const;

const ctaSectionStyle = {
  backgroundColor: '#0f0f14',
  padding: `24px ${spacingV2.cardPadding} 48px ${spacingV2.cardPadding}`,
  textAlign: 'center' as const,
} as const;

export default function Reminder24hMaster(): ReactNode {
  return (
    <LayoutMasterV2 lang="ru">
      <SmallCapsLabel>
        <I18n k="reminder24h.smallCapsLabel" />
      </SmallCapsLabel>

      <HeroHeading>
        <I18n k="reminder24h.heading" />
      </HeroHeading>

      <Section style={subheadSectionStyle} className="qleex-card">
        <Text style={subheadTextStyle} className="qleex-text-secondary">
          <I18n k="reminder24h.intro.master" />
        </Text>
      </Section>

      <InfoCard>
        <InfoRow label={<I18n k="booking.service" />} value={<Var k="serviceName" />} />
        <InfoRow label={<I18n k="booking.client" />} value={<Var k="counterpartyDisplayName" />} />
        <InfoRow label={<I18n k="booking.when" />} value={<Var k="startsAt" />} last />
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
