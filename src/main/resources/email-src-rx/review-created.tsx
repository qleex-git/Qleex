/**
 * REVIEW_CREATED — ADR 0012 Wave 3.3b port.
 * Master receives this when client posts review. Gold stars + italic snippet.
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
const cardSlimStyle = { backgroundColor: colors.surfaceCard, padding: `0 ${layout.cardPadding} 8px ${layout.cardPadding}` } as const;
const cardBottomStyle = { backgroundColor: colors.surfaceCard, padding: `16px ${layout.cardPadding} 32px ${layout.cardPadding}` } as const;
const headingStyle = { color: colors.dark, fontSize: '22px', lineHeight: '30px', fontWeight: 600, margin: '0 0 8px 0', fontFamily: "'Lora', Georgia, 'Times New Roman', serif" } as const;
const introStyle = { color: colors.textSecondary, fontSize: '15px', lineHeight: '22px', margin: '0 0 16px 0' } as const;
const reviewBoxStyle = { backgroundColor: colors.surfaceAccentGold, borderRadius: '14px', padding: '20px' } as const;
const starsStyle = { color: colors.gold, fontSize: '22px', lineHeight: '28px', fontWeight: 700, margin: '0 0 8px 0' } as const;
const snippetStyle = { color: colors.textMutedHover, fontSize: '14px', lineHeight: '20px', margin: '0 0 8px 0', fontStyle: 'italic' as const } as const;
const attributionStyle = { color: colors.textMuted, fontSize: '13px', lineHeight: '20px', margin: 0 } as const;

export default function ReviewCreated(): ReactNode {
  return (
    <Layout lang="ru">
      <Header />
      <Section style={cardStyle} className="qleex-card">
        <Text style={headingStyle} className="qleex-display qleex-text"><Var k="heading" /></Text>
        <Text style={introStyle} className="qleex-text-secondary"><Var k="intro" /></Text>
      </Section>
      <Section style={cardSlimStyle} className="qleex-card">
        <div style={reviewBoxStyle}>
          <Text style={starsStyle}><Var k="ratingStars" /></Text>
          <Text style={snippetStyle} className="qleex-text-secondary">{`«[[\${reviewSnippet}]]»`}</Text>
          <Text style={attributionStyle} className="qleex-mute">{`— [[\${clientDisplayName}]]`}</Text>
        </div>
      </Section>
      <Section style={cardBottomStyle} className="qleex-card">
        <Button href={TH.attr('ctaUrl')} label={`[[\${ctaLabel}]]`} width={220} />
      </Section>
      <LegalFooter />
    </Layout>
  );
}
