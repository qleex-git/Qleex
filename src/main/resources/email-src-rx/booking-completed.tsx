/**
 * BOOKING_COMPLETED — ADR 0012 Wave 3.3a port.
 * Post-visit, asks for review. Warm-gold accent (#FBF7EE).
 */
import { Section, Text } from '@react-email/components';
import type { ReactNode } from 'react';
import { Hide, Show, TH, Var } from '@qleex/email-components/bridge';
import { Button } from '@qleex/email-components/components/Button';
import { Header } from '@qleex/email-components/components/Header';
import { Layout } from '@qleex/email-components/components/Layout';
import { LegalFooter } from '@qleex/email-components/components/LegalFooter';
import { colors, layout } from '@qleex/email-components/tokens';

const cardStyle = { backgroundColor: colors.surfaceCard, padding: layout.cardPadding } as const;
const cardSlimStyle = { backgroundColor: colors.surfaceCard, padding: `0 ${layout.cardPadding} 8px ${layout.cardPadding}` } as const;
const cardBottomStyle = { backgroundColor: colors.surfaceCard, padding: `16px ${layout.cardPadding} 32px ${layout.cardPadding}` } as const;
const headingStyle = { color: colors.dark, fontSize: '22px', lineHeight: '30px', fontWeight: 600, margin: '0 0 8px 0', fontFamily: "'Lora', Georgia, 'Times New Roman', serif" } as const;
const introStyle = { color: colors.textSecondary, fontSize: '15px', lineHeight: '22px', margin: '0 0 16px 0' } as const;
// Warm-gold accent (#FBF7EE) — celebratory tint for completed visits.
const goldBoxStyle = { backgroundColor: colors.surfaceAccentGold, borderRadius: '14px', padding: '20px' } as const;
const serviceNameStyle = { color: colors.dark, fontSize: '15px', lineHeight: '22px', fontWeight: 600, margin: '0 0 4px 0' } as const;
const detailLineStyle = { color: colors.textMutedHover, fontSize: '14px', lineHeight: '20px', margin: 0 } as const;
const paymentNoteOnline = { color: colors.violet, fontSize: '13px', lineHeight: '20px', margin: '8px 0 0 0' } as const;
const paymentNoteOffline = { ...paymentNoteOnline, color: colors.textSecondary } as const;

export default function BookingCompleted(): ReactNode {
  return (
    <Layout lang="ru">
      <Header />
      <Section style={cardStyle} className="qleex-card">
        <Text style={headingStyle} className="qleex-display qleex-text"><Var k="heading" /></Text>
        <Text style={introStyle} className="qleex-text-secondary"><Var k="intro" /></Text>
      </Section>
      <Section style={cardSlimStyle} className="qleex-card">
        <div style={goldBoxStyle}>
          <Text style={serviceNameStyle} className="qleex-text"><Var k="serviceName" /></Text>
          <Text style={detailLineStyle} className="qleex-text-secondary">{`[[#{booking.master}]]: [[\${masterDisplayName}]]`}</Text>
          <Show when="paymentsEnabled">
            <Text style={paymentNoteOnline}>{`[[#{booking.paymentReceipt.online}]]`}</Text>
          </Show>
          <Hide when="paymentsEnabled">
            <Text style={paymentNoteOffline}>{`[[#{booking.paymentReceipt.onsite}]]`}</Text>
          </Hide>
        </div>
      </Section>
      <Section style={cardBottomStyle} className="qleex-card">
        <Button href={TH.attr('ctaUrl')} label={`[[\${ctaLabel}]]`} width={220} />
      </Section>
      <LegalFooter />
    </Layout>
  );
}
