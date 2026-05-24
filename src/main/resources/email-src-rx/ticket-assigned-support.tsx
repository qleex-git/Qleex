/**
 * TICKET_ASSIGNED — SUPPORT recipient. Sent to the assigned support agent
 * when a ticket lands in their queue. Triggers: SupportTicketService.assignTicket.
 *
 * Etalon = otp-login-support (LayoutSupportV2).
 */
import type { ReactNode } from 'react';
import { I18n, Var } from '@qleex/email-components/bridge';
import { LegalFooter } from '@qleex/email-components/components/LegalFooter';
import { Section, Text } from '@react-email/components';
import { LayoutSupportV2 } from './_local/LayoutSupportV2.js';
import { SmallCapsLabel } from './_local/SmallCapsLabel.js';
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
const ctaSectionStyle = {
  backgroundColor: colorsV2.surfaceCard,
  padding: `24px ${spacingV2.cardPadding} 48px ${spacingV2.cardPadding}`,
  textAlign: 'center' as const,
} as const;

export default function TicketAssignedSupport(): ReactNode {
  return (
    <LayoutSupportV2 lang="ru">
      <SmallCapsLabel paddingTop="24px" paddingBottom="16px">
        <I18n k="ticketAssignedSupport.smallCapsLabel" />
      </SmallCapsLabel>

      <Section style={subheadSectionStyle} className="qleex-card">
        <Text style={subheadTextStyle} className="qleex-text-secondary">
          <I18n k="ticketAssignedSupport.intro" />
        </Text>
      </Section>

      <InfoCard>
        <InfoRow label={<I18n k="ticket.id" />} value={<Var k="ticketId" />} />
        <InfoRow label={<I18n k="ticket.subject" />} value={<Var k="ticketSubject" />} />
        <InfoRow label={<I18n k="ticket.category" />} value={<Var k="ticketCategory" />} />
        <InfoRow label={<I18n k="ticket.severity" />} value={<Var k="ticketSeverity" />} />
        <InfoRow label={<I18n k="ticket.assignedBy" />} value={<Var k="assignedBy" />} last />
      </InfoCard>

      <Section style={ctaSectionStyle} className="qleex-card">
        <ButtonV2 href={'[[${ctaUrl}]]'} label={'[[${ctaLabel}]]'} mode="violet" width={260} />
      </Section>

      <LegalFooter />
    </LayoutSupportV2>
  );
}
