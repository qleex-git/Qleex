/**
 * BOOKING_RESCHEDULED — ADR 0012 Wave 3.3a port.
 * Before/after time pair with strikethrough on old, violet on new.
 */
import { Section, Text } from '@react-email/components';
import type { ReactNode } from 'react';
import { I18n, TH, Var } from '@qleex/email-components/bridge';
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
const accentBoxStyle = { backgroundColor: colors.surfaceAccent, borderRadius: '14px', padding: '20px' } as const;
const serviceNameStyle = { color: colors.dark, fontSize: '15px', lineHeight: '22px', fontWeight: 600, margin: '0 0 12px 0' } as const;
const mutedLabelStyle = { color: colors.textMuted, fontSize: '13px', lineHeight: '20px', margin: '0 0 4px 0' } as const;
const oldTimeStyle = { color: colors.textMutedHover, fontSize: '14px', lineHeight: '20px', fontWeight: 600, margin: '0 0 8px 0', textDecoration: 'line-through' } as const;
const mutedNowLabelStyle = { ...mutedLabelStyle, margin: '4px 0 4px 0' } as const;
const newTimeStyle = { color: colors.violet, fontSize: '15px', lineHeight: '22px', fontWeight: 600, margin: 0 } as const;

export default function BookingRescheduled(): ReactNode {
  return (
    <Layout lang="ru">
      <Header />
      <Section style={cardStyle} className="qleex-card">
        <Text style={headingStyle} className="qleex-display qleex-text"><Var k="heading" /></Text>
        <Text style={introStyle} className="qleex-text-secondary"><Var k="intro" /></Text>
      </Section>
      <Section style={cardSlimStyle} className="qleex-card">
        <div style={accentBoxStyle}>
          <Text style={serviceNameStyle} className="qleex-text"><Var k="serviceName" /></Text>
          <Text style={mutedLabelStyle} className="qleex-mute"><I18n k="reschedule.was" /></Text>
          <Text style={oldTimeStyle} className="qleex-text-secondary"><Var k="oldStartsAt" /></Text>
          <Text style={mutedNowLabelStyle} className="qleex-mute"><I18n k="reschedule.now" /></Text>
          <Text style={newTimeStyle}><Var k="newStartsAt" /></Text>
        </div>
      </Section>
      <Section style={cardBottomStyle} className="qleex-card">
        <Button href={TH.attr('ctaUrl')} label={`[[\${ctaLabel}]]`} width={220} />
      </Section>
      <LegalFooter />
    </Layout>
  );
}
