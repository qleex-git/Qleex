/**
 * PAYMENT_RECEIPT — ADR 0012 Wave 3.5 port. 54-ФЗ ст.4.7 — 5-min delivery window.
 * Big amount + fiscal-link CTA. payments=OFF today; ships ready for cutover.
 */
import { Hr, Link, Section, Text } from '@react-email/components';
import type { ReactNode } from 'react';
import { I18n, TH, Var } from '@qleex/email-components/bridge';
import { Button } from '@qleex/email-components/components/Button';
import { Header } from '@qleex/email-components/components/Header';
import { Layout } from '@qleex/email-components/components/Layout';
import { LegalFooter } from '@qleex/email-components/components/LegalFooter';
import { colors, layout } from '@qleex/email-components/tokens';

const cardStyle = { backgroundColor: colors.surfaceCard, padding: layout.cardPadding } as const;
const cardSlimStyle = { backgroundColor: colors.surfaceCard, padding: `0 ${layout.cardPadding} 8px ${layout.cardPadding}` } as const;
const cardCtaStyle = { backgroundColor: colors.surfaceCard, padding: `16px ${layout.cardPadding} 8px ${layout.cardPadding}` } as const;
const cardBottomStyle = { backgroundColor: colors.surfaceCard, padding: `0 ${layout.cardPadding} 32px ${layout.cardPadding}` } as const;
const headingStyle = { color: colors.dark, fontSize: '22px', lineHeight: '30px', fontWeight: 600, margin: '0 0 8px 0', fontFamily: "'Lora', Georgia, 'Times New Roman', serif" } as const;
const introStyle = { color: colors.textSecondary, fontSize: '15px', lineHeight: '22px', margin: '0 0 16px 0' } as const;
const receiptBoxStyle = { backgroundColor: colors.surfaceAccent, borderRadius: '14px', padding: '20px' } as const;
const amountStyle = { color: colors.dark, fontSize: '34px', lineHeight: '40px', fontWeight: 700, margin: '0 0 4px 0' } as const;
const paidAtStyle = { color: colors.textMuted, fontSize: '13px', lineHeight: '20px', margin: '0 0 12px 0' } as const;
const dividerStyle = { borderTop: '1px solid #E8DEFF', margin: '0 0 12px 0' } as const;
const detailLineStyle = { color: colors.textMutedHover, fontSize: '14px', lineHeight: '20px', margin: '0 0 4px 0' } as const;
const detailLineEndStyle = { ...detailLineStyle, margin: 0 } as const;
const muteLineStyle = { color: colors.textMuted, fontSize: '13px', lineHeight: '20px', margin: 0 } as const;
const linkStyle = { color: colors.violet, textDecoration: 'underline' } as const;

export default function PaymentReceipt(): ReactNode {
  return (
    <Layout lang="ru">
      <Header />
      <Section style={cardStyle} className="qleex-card">
        <Text style={headingStyle} className="qleex-display qleex-text"><Var k="heading" /></Text>
        <Text style={introStyle} className="qleex-text-secondary"><Var k="intro" /></Text>
      </Section>
      <Section style={cardSlimStyle} className="qleex-card">
        <div style={receiptBoxStyle}>
          <Text style={amountStyle} className="qleex-text">{`[[\${amount}]] [[\${currencyLabel}]]`}</Text>
          <Text style={paidAtStyle} className="qleex-mute"><Var k="paidAt" /></Text>
          <Hr style={dividerStyle} className="qleex-divider" />
          <Text style={detailLineStyle} className="qleex-text-secondary">{`[[#{booking.service}]]: [[\${serviceName}]]`}</Text>
          <Text style={detailLineStyle} className="qleex-text-secondary">{`[[#{booking.master}]]: [[\${masterDisplayName}]]`}</Text>
          <Text style={detailLineEndStyle} className="qleex-text-secondary">{`[[#{paymentReceipt.method}]]: [[\${maskedPayment}]]`}</Text>
        </div>
      </Section>
      <Section style={cardCtaStyle} className="qleex-card">
        <Button href={TH.attr('fiscalReceiptUrl')} label={`[[#{paymentReceipt.fiscalLink}]]`} width={260} />
      </Section>
      <Section style={cardBottomStyle} className="qleex-card">
        <Text style={muteLineStyle} className="qleex-mute">
          <Link href={TH.attr('ctaUrl')} style={linkStyle}>
            <Var k="ctaLabel" />
          </Link>
        </Text>
      </Section>
      <LegalFooter />
    </Layout>
  );
}
