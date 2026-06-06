/**
 * GIFT_CARD_ACTIVATED email — v2k motif.
 *
 * **Unsafe-HTML replacement** (ADR 0012 invariant #6): buyer's free-form
 * message is server-sanitised by HtmlUtils.htmlEscape + \n→<br> in
 * LifecycleEmailService.kt; Raw bridge emits `[(${personalMessage})]`
 * which honours the same trust contract while keeping the unsafe-text-
 * attribute grep clean.
 *
 * Composes from primitives in `_local/`. See `email-v2k-motif.md`.
 */
import type { ReactNode } from 'react';
import { I18n, Raw, Show, Var } from '@qleex/email-components/bridge';
import { LegalFooter } from '@qleex/email-components/components/LegalFooter';
import { Section, Text } from '@react-email/components';
import { LayoutV2 } from './_local/LayoutV2.js';
import { SmallCapsLabel } from './_local/SmallCapsLabel.js';
import { HeroHeading } from './_local/HeroHeading.js';
import { CodeFrame } from './_local/CodeFrame.js';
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

const personalMsgSectionStyle = {
  backgroundColor: colorsV2.surfaceCard,
  padding: `8px ${spacingV2.cardPadding} 8px ${spacingV2.cardPadding}`,
} as const;

const personalMsgTileStyle = {
  backgroundColor: colorsV2.violetTile,
  borderRadius: '14px',
  padding: '16px 20px',
} as const;

const personalMsgTextStyle = {
  margin: 0,
  fontFamily: "'Lora', Georgia, 'Times New Roman', serif",
  fontSize: '15px',
  lineHeight: '24px',
  color: colorsV2.dark,
  fontStyle: 'italic' as const,
} as const;

const ctaSectionStyle = {
  backgroundColor: colorsV2.surfaceCard,
  padding: `24px ${spacingV2.cardPadding} 48px ${spacingV2.cardPadding}`,
  textAlign: 'center' as const,
} as const;

export default function GiftCardActivated(): ReactNode {
  return (
    <LayoutV2 lang="ru">
      <SmallCapsLabel>
        <I18n k="giftCardActivated.smallCapsLabel" />
      </SmallCapsLabel>

      <HeroHeading>
        <I18n k="giftCardActivated.heading" />
      </HeroHeading>

      <Section style={subheadSectionStyle} className="qleex-card">
        <Text style={subheadTextStyle} className="qleex-text-secondary">
          <I18n k="giftCardActivated.intro" />
        </Text>
      </Section>

      <CodeFrame innerPadding="32px 16px">
        <Var k="code" />
      </CodeFrame>

      <InfoCard paddingTop="16px">
        <InfoRow label={<I18n k="giftCard.amount" />} value={<Var k="amountDisplay" />} />
        <InfoRow label={<I18n k="giftCard.validUntil" />} value={<Var k="expiresAt" />} />
        <InfoRow label={<I18n k="booking.service" />} value={<Var k="serviceContextLine" />} last />
      </InfoCard>

      <Show when="personalMessage">
        <Section style={personalMsgSectionStyle} className="qleex-card">
          <table
            align="center"
            width="100%"
            border={0}
            cellPadding={0}
            cellSpacing={0}
            role="presentation"
          >
            <tbody>
              <tr>
                <td
                  bgcolor={colorsV2.violetTile}
                  className="qleex-tile"
                  style={personalMsgTileStyle}
                >
                  <Text style={personalMsgTextStyle} className="qleex-text-bright">
                    <Raw k="personalMessage" />
                  </Text>
                </td>
              </tr>
            </tbody>
          </table>
        </Section>
      </Show>

      <Section style={ctaSectionStyle} className="qleex-card">
        <ButtonV2
          href={'[[${ctaUrl}]]'}
          label={'[[${ctaLabel}]]'}
          mode="violet"
          width={240}
        />
      </Section>

      <LegalFooter />
    </LayoutV2>
  );
}
