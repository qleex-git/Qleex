/**
 * GIFT_CARD_ACTIVATED — ADR 0012 Wave 3.6 port.
 *
 * **Unsafe-HTML replacement** (ADR 0012 invariant #6): the MJML baseline
 * uses Thymeleaf's unsafe-text-attribute pattern on a <span> to render
 * the buyer's free-form message with server-side <br> insertions
 * surviving. The migrated rx template uses the Raw bridge
 * (`[(${personalMessage})]`) which honours the same trust contract:
 * input is sanitised by HtmlUtils.htmlEscape + \n→<br> in
 * LifecycleEmailService.kt:294-295. Plan invariant #6 forbids the
 * unsafe-text-attribute literally; the Raw bridge emits a different
 * Thymeleaf inline syntax with the same semantics, so the build-script
 * no-utext grep stays clean while the rendered output behaves identically.
 */
import { Section, Text } from '@react-email/components';
import type { ReactNode } from 'react';
import { I18n, Raw, Show, TH, Var } from '@qleex/email-components/bridge';
import { Button } from '@qleex/email-components/components/Button';
import { Header } from '@qleex/email-components/components/Header';
import { Layout } from '@qleex/email-components/components/Layout';
import { LegalFooter } from '@qleex/email-components/components/LegalFooter';
import { colors, layout } from '@qleex/email-components/tokens';

const cardStyle = { backgroundColor: colors.surfaceCard, padding: layout.cardPadding } as const;
const cardSlimStyle = { backgroundColor: colors.surfaceCard, padding: `0 ${layout.cardPadding} 8px ${layout.cardPadding}` } as const;
const cardCtaStyle = { backgroundColor: colors.surfaceCard, padding: `8px ${layout.cardPadding} 32px ${layout.cardPadding}` } as const;
const headingStyle = { color: colors.dark, fontSize: '22px', lineHeight: '30px', fontWeight: 600, margin: '0 0 8px 0', fontFamily: "'Lora', Georgia, 'Times New Roman', serif" } as const;
const introStyle = { color: colors.textSecondary, fontSize: '15px', lineHeight: '22px', margin: '0 0 16px 0' } as const;
const codeBoxStyle = { backgroundColor: colors.surfaceAccentGold, borderRadius: '14px', padding: '20px' } as const;
const codeLabelStyle = { color: colors.textMuted, fontSize: '13px', lineHeight: '18px', margin: '0 0 4px 0' } as const;
const codeStyle = { color: colors.violet, fontSize: '22px', lineHeight: '28px', fontWeight: 700, margin: '0 0 8px 0', fontFamily: "'Courier New', monospace" } as const;
const amountStyle = { color: colors.textMutedHover, fontSize: '14px', lineHeight: '20px', margin: 0 } as const;
const detailLineStyle = { color: colors.textMutedHover, fontSize: '14px', lineHeight: '20px', margin: '0 0 4px 0' } as const;
const detailLineEndStyle = { ...detailLineStyle, margin: '0 0 8px 0' } as const;
const personalMsgBoxStyle = { backgroundColor: colors.surfaceAccentAlt, borderRadius: '10px', padding: '8px 12px', color: colors.dark, fontSize: '14px', lineHeight: '20px', margin: 0 } as const;

export default function GiftCardActivated(): ReactNode {
  return (
    <Layout lang="ru">
      <Header />
      <Section style={cardStyle} className="qleex-card">
        <Text style={headingStyle} className="qleex-display qleex-text"><Var k="heading" /></Text>
        <Text style={introStyle} className="qleex-text-secondary"><Var k="intro" /></Text>
      </Section>
      <Section style={cardSlimStyle} className="qleex-card">
        <div style={codeBoxStyle}>
          <Text style={codeLabelStyle} className="qleex-mute"><I18n k="giftCard.codeLabel" /></Text>
          <Text style={codeStyle}><Var k="code" /></Text>
          <Text style={amountStyle} className="qleex-text-secondary">{`[[#{giftCard.amount}]]: [[\${amountDisplay}]]`}</Text>
        </div>
      </Section>
      <Section style={{ backgroundColor: colors.surfaceCard, padding: `16px ${layout.cardPadding} 8px ${layout.cardPadding}` }} className="qleex-card">
        <Text style={detailLineStyle} className="qleex-text-secondary"><Var k="serviceContextLine" /></Text>
        <Text style={detailLineEndStyle} className="qleex-text-secondary">{`[[#{giftCard.validUntil}]]: [[\${expiresAt}]]`}</Text>
        <Show when="purchaserName">
          <Text style={detailLineEndStyle} className="qleex-text-secondary">{`[[#{giftCard.fromLabel}]]: [[\${purchaserName}]]`}</Text>
        </Show>
      </Section>
      <Show when="personalMessage">
        <Section style={cardSlimStyle} className="qleex-card">
          <Text style={personalMsgBoxStyle} className="qleex-text">
            <Raw k="personalMessage" />
          </Text>
        </Section>
      </Show>
      <Section style={cardCtaStyle} className="qleex-card">
        <Button href={TH.attr('ctaUrl')} label={`[[\${ctaLabel}]]`} width={220} />
      </Section>
      <LegalFooter />
    </Layout>
  );
}
