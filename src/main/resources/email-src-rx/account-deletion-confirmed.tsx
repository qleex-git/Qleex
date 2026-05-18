/**
 * ACCOUNT_DELETION_CONFIRMED — ADR 0012 Wave 3.2 port.
 *
 * Sent the moment 152-ФЗ retention timer expires and PII is zeroed.
 * The LAST email a user will ever receive — anchor for any future
 * audits / RKN inquiries. NO CTA: the account is gone.
 *
 * Thymeleaf model: heading, intro, requestedAt, deletedAt, recoveryWindowText.
 */
import { Section, Text } from '@react-email/components';
import type { ReactNode } from 'react';
import { I18n, Var } from '@qleex/email-components/bridge';
import { Header } from '@qleex/email-components/components/Header';
import { Layout } from '@qleex/email-components/components/Layout';
import { LegalFooter } from '@qleex/email-components/components/LegalFooter';
import { colors, layout } from '@qleex/email-components/tokens';

const cardStyle = { backgroundColor: colors.surfaceCard, padding: layout.cardPadding } as const;
const cardMidStyle = {
  backgroundColor: colors.surfaceCard,
  padding: `0 ${layout.cardPadding} ${layout.cardPadding} ${layout.cardPadding}`,
} as const;
const cardBottomStyle = {
  backgroundColor: colors.surfaceCard,
  padding: `0 ${layout.cardPadding} 32px ${layout.cardPadding}`,
} as const;
const headingStyle = {
  color: colors.dark, fontSize: '22px', lineHeight: '30px', fontWeight: 600,
  margin: '0 0 8px 0', fontFamily: "'Lora', Georgia, 'Times New Roman', serif",
} as const;
const introStyle = {
  color: colors.textSecondary, fontSize: '15px', lineHeight: '22px', margin: '0 0 16px 0',
} as const;
const accentBoxStyle = {
  backgroundColor: colors.surfaceAccent, borderRadius: '14px', padding: '20px',
} as const;
const detailLabelStyle = {
  color: colors.textMuted, fontSize: '13px', lineHeight: '18px', margin: '0 0 4px 0',
} as const;
const detailValueStyle = {
  color: colors.textMutedHover, fontSize: '14px', lineHeight: '20px', margin: '0 0 12px 0',
} as const;
const detailValueEndStyle = { ...detailValueStyle, margin: 0 } as const;
const muteStyle = {
  color: colors.textMuted, fontSize: '13px', lineHeight: '20px', margin: 0,
} as const;

export default function AccountDeletionConfirmed(): ReactNode {
  return (
    <Layout lang="ru">
      <Header />
      <Section style={cardStyle} className="qleex-card">
        <Text style={headingStyle} className="qleex-display qleex-text">
          <Var k="heading" />
        </Text>
        <Text style={introStyle} className="qleex-text-secondary">
          <Var k="intro" />
        </Text>
      </Section>
      <Section style={cardMidStyle} className="qleex-card">
        <div style={accentBoxStyle}>
          <Text style={detailLabelStyle} className="qleex-mute">
            <I18n k="accountDeletion.requestedAt" />
          </Text>
          <Text style={detailValueStyle} className="qleex-text-secondary">
            <Var k="requestedAt" />
          </Text>
          <Text style={detailLabelStyle} className="qleex-mute">
            <I18n k="accountDeletion.deletedAt" />
          </Text>
          <Text style={detailValueEndStyle} className="qleex-text-secondary">
            <Var k="deletedAt" />
          </Text>
        </div>
      </Section>
      <Section style={cardBottomStyle} className="qleex-card">
        <Text style={muteStyle} className="qleex-mute">
          <Var k="recoveryWindowText" />
        </Text>
      </Section>
      <LegalFooter />
    </Layout>
  );
}
