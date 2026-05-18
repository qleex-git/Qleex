/**
 * EMAIL_CHANGED_CONFIRMED — ADR 0012 Wave 3.6 port.
 * Final confirmation to BOTH old + new addresses. Operational closure (NOT
 * a security alert — that's email-change-alert).
 */
import { Section, Text } from '@react-email/components';
import type { ReactNode } from 'react';
import { I18n, Var } from '@qleex/email-components/bridge';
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
const detailLabelStyle = { color: colors.textMuted, fontSize: '13px', lineHeight: '18px', margin: '0 0 4px 0' } as const;
const detailOldStyle = { color: colors.textMutedHover, fontSize: '14px', lineHeight: '20px', margin: '0 0 12px 0' } as const;
const detailNewStyle = { color: colors.violet, fontSize: '14px', lineHeight: '20px', fontWeight: 600, margin: '0 0 12px 0' } as const;
const detailWhenStyle = { color: colors.textMutedHover, fontSize: '14px', lineHeight: '20px', margin: 0 } as const;
const helpStyle = { color: colors.textMuted, fontSize: '13px', lineHeight: '20px', margin: 0 } as const;

export default function EmailChangedConfirmed(): ReactNode {
  return (
    <Layout lang="ru">
      <Header />
      <Section style={cardStyle} className="qleex-card">
        <Text style={headingStyle} className="qleex-display qleex-text"><Var k="heading" /></Text>
        <Text style={introStyle} className="qleex-text-secondary"><Var k="intro" /></Text>
      </Section>
      <Section style={cardSlimStyle} className="qleex-card">
        <div style={accentBoxStyle}>
          <Text style={detailLabelStyle} className="qleex-mute"><I18n k="emailChange.from" /></Text>
          <Text style={detailOldStyle} className="qleex-text-secondary"><Var k="oldEmail" /></Text>
          <Text style={detailLabelStyle} className="qleex-mute"><I18n k="emailChange.to" /></Text>
          <Text style={detailNewStyle}><Var k="newEmail" /></Text>
          <Text style={detailLabelStyle} className="qleex-mute"><I18n k="security.when" /></Text>
          <Text style={detailWhenStyle} className="qleex-text-secondary"><Var k="changedAt" /></Text>
        </div>
      </Section>
      <Section style={cardBottomStyle} className="qleex-card">
        <Text style={helpStyle} className="qleex-mute"><I18n k="emailChange.confirmedHelp" /></Text>
      </Section>
      <LegalFooter />
    </Layout>
  );
}
