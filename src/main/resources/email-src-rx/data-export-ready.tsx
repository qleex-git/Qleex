/**
 * DATA_EXPORT_READY — ADR 0012 Wave 3.2 port.
 *
 * Sent when a 152-ФЗ ст.14 export job finishes. The download link is
 * signed with a 7-day TTL; after expiry the operator regenerates from
 * the audit trail.
 *
 * Thymeleaf model: heading, intro, downloadUrl, expiresAt, fileSize, ctaLabel.
 */
import { Section, Text } from '@react-email/components';
import type { ReactNode } from 'react';
import { TH, Var } from '@qleex/email-components/bridge';
import { Button } from '@qleex/email-components/components/Button';
import { Header } from '@qleex/email-components/components/Header';
import { Layout } from '@qleex/email-components/components/Layout';
import { LegalFooter } from '@qleex/email-components/components/LegalFooter';
import { colors, layout } from '@qleex/email-components/tokens';

const cardStyle = { backgroundColor: colors.surfaceCard, padding: layout.cardPadding } as const;
const cardSlimStyle = {
  backgroundColor: colors.surfaceCard,
  padding: `0 ${layout.cardPadding} 8px ${layout.cardPadding}`,
} as const;
const cardBottomStyle = {
  backgroundColor: colors.surfaceCard,
  padding: `16px ${layout.cardPadding} 32px ${layout.cardPadding}`,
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
const detailLineStyle = {
  color: colors.textMutedHover, fontSize: '14px', lineHeight: '20px', margin: '0 0 4px 0',
} as const;
const muteLineStyle = {
  color: colors.textMuted, fontSize: '13px', lineHeight: '18px', margin: 0,
} as const;

export default function DataExportReady(): ReactNode {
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
      <Section style={cardSlimStyle} className="qleex-card">
        <div style={accentBoxStyle}>
          <Text style={detailLineStyle} className="qleex-text-secondary">
            {`[[#{dataExport.fileLabel}]]: [[\${fileSize}]]`}
          </Text>
          <Text style={muteLineStyle} className="qleex-mute">
            {`[[#{dataExport.expiresAt}]] [[\${expiresAt}]]`}
          </Text>
        </div>
      </Section>
      <Section style={cardBottomStyle} className="qleex-card">
        <Button href={TH.attr('downloadUrl')} label={`[[\${ctaLabel}]]`} width={240} />
      </Section>
      <LegalFooter />
    </Layout>
  );
}
