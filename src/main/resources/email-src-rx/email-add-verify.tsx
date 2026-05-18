/**
 * EMAIL_ADD_VERIFY — ADR 0012 Wave 3.6 port.
 * OTP code for attaching new email to phone-OTP account.
 * Same code-box layout as otp-login + email-change-verify.
 */
import { Section, Text } from '@react-email/components';
import type { ReactNode } from 'react';
import { Var } from '@qleex/email-components/bridge';
import { Header } from '@qleex/email-components/components/Header';
import { Layout } from '@qleex/email-components/components/Layout';
import { LegalFooter } from '@qleex/email-components/components/LegalFooter';
import { colors, layout } from '@qleex/email-components/tokens';

const cardStyle = { backgroundColor: colors.surfaceCard, padding: layout.cardPadding } as const;
const codeBoxCard = { backgroundColor: colors.surfaceCard, padding: `0 ${layout.cardPadding} ${layout.cardPadding} ${layout.cardPadding}` } as const;
const cardBottomStyle = { backgroundColor: colors.surfaceCard, padding: `0 ${layout.cardPadding} 32px ${layout.cardPadding}` } as const;
const headingStyle = { color: colors.dark, fontSize: '22px', lineHeight: '30px', fontWeight: 600, margin: '0 0 8px 0', fontFamily: "'Lora', Georgia, 'Times New Roman', serif" } as const;
const introStyle = { color: colors.textSecondary, fontSize: '15px', lineHeight: '22px', margin: '0 0 16px 0' } as const;
const codeBoxStyle = { backgroundColor: colors.surfaceAccent, borderRadius: '14px', padding: '20px', textAlign: 'center' as const } as const;
const codeTextStyle = { color: colors.dark, fontSize: '40px', lineHeight: '52px', fontWeight: 700, letterSpacing: '12px', margin: 0, textAlign: 'center' as const } as const;
const muteStyle = { color: colors.textMuted, fontSize: '13px', lineHeight: '20px', margin: '0 0 4px 0' } as const;
const muteEndStyle = { ...muteStyle, margin: 0 } as const;

export default function EmailAddVerify(): ReactNode {
  return (
    <Layout lang="ru">
      <Header />
      <Section style={cardStyle} className="qleex-card">
        <Text style={headingStyle} className="qleex-display qleex-text"><Var k="heading" /></Text>
        <Text style={introStyle} className="qleex-text-secondary"><Var k="intro" /></Text>
      </Section>
      <Section style={codeBoxCard} className="qleex-card">
        <div style={codeBoxStyle}>
          <Text style={codeTextStyle} className="qleex-text qleex-text-mso"><Var k="code" /></Text>
        </div>
      </Section>
      <Section style={cardBottomStyle} className="qleex-card">
        <Text style={muteStyle} className="qleex-mute"><Var k="ttlText" /></Text>
        <Text style={muteEndStyle} className="qleex-mute"><Var k="didNotRequest" /></Text>
      </Section>
      <LegalFooter />
    </Layout>
  );
}
