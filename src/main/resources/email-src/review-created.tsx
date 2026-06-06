/**
 * REVIEW_CREATED email — v2k motif. Master receives this when client posts
 * review. Gold stars + italic snippet. Composes from primitives in `_local/`.
 * See `email-v2k-motif.md`.
 */
import type { ReactNode } from 'react';
import { I18n, Var } from '@qleex/email-components/bridge';
import { LegalFooter } from '@qleex/email-components/components/LegalFooter';
import { Section, Text } from '@react-email/components';
import { LayoutMasterV2 } from './_local/LayoutMasterV2.js';
import { SmallCapsLabel } from './_local/SmallCapsLabel.js';
import { HeroHeading } from './_local/HeroHeading.js';
import { ButtonV2 } from './_local/ButtonV2.js';
import { colorsV2, spacingV2 } from './_local/tokensV2.js';

const subheadSectionStyle = {
  backgroundColor: colorsV2.surfaceCard,
  padding: `0 ${spacingV2.cardPadding} 24px ${spacingV2.cardPadding}`,
  textAlign: 'center' as const,
} as const;

const subheadTextStyle = {
  margin: 0,
  fontFamily: "'Inter',sans-serif",
  fontSize: '15px',
  lineHeight: '22px',
  color: '#6B5F85',
} as const;

const reviewSectionStyle = {
  backgroundColor: colorsV2.surfaceCard,
  padding: `0 ${spacingV2.cardPadding} 24px ${spacingV2.cardPadding}`,
} as const;

const reviewTileStyle = {
  backgroundColor: colorsV2.violetTile,
  borderRadius: '18px',
  padding: '24px 28px',
  textAlign: 'center' as const,
} as const;

const starsStyle = {
  margin: 0,
  fontFamily: "'Inter',sans-serif",
  fontSize: '28px',
  lineHeight: '32px',
  color: colorsV2.gold,
  letterSpacing: '0.06em',
} as const;

const snippetStyle = {
  margin: '12px 0 0 0',
  fontFamily: "'Lora', Georgia, 'Times New Roman', serif",
  fontSize: '16px',
  lineHeight: '24px',
  color: colorsV2.dark,
  fontStyle: 'italic' as const,
} as const;

const attributionStyle = {
  margin: '8px 0 0 0',
  fontFamily: "'Inter',sans-serif",
  fontSize: '13px',
  lineHeight: '20px',
  color: '#6E6188',
} as const;

const ctaSectionStyle = {
  backgroundColor: colorsV2.surfaceCard,
  padding: `8px ${spacingV2.cardPadding} 48px ${spacingV2.cardPadding}`,
  textAlign: 'center' as const,
} as const;

export default function ReviewCreated(): ReactNode {
  return (
    <LayoutMasterV2 lang="ru">
      <SmallCapsLabel>
        <I18n k="reviewCreated.smallCapsLabel" />
      </SmallCapsLabel>

      <HeroHeading>
        <I18n k="reviewCreated.heading" />
      </HeroHeading>

      <Section style={subheadSectionStyle} className="qleex-card">
        <Text style={subheadTextStyle} className="qleex-text-secondary">
          <I18n k="reviewCreated.intro" args={['serviceName']} />
        </Text>
      </Section>

      <Section style={reviewSectionStyle} className="qleex-card">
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
                style={reviewTileStyle}
              >
                <Text style={starsStyle}>
                  <Var k="ratingStars" />
                </Text>
                <Text style={snippetStyle} className="qleex-text-bright">
                  {'«[[${reviewSnippet}]]»'}
                </Text>
                <Text style={attributionStyle} className="qleex-mute">
                  {'— [[${clientDisplayName}]]'}
                </Text>
              </td>
            </tr>
          </tbody>
        </table>
      </Section>

      <Section style={ctaSectionStyle} className="qleex-card">
        <ButtonV2
          href={'[[${ctaUrl}]]'}
          label={'[[${ctaLabel}]]'}
          mode="violet"
          width={240}
        />
      </Section>

      <LegalFooter />
    </LayoutMasterV2>
  );
}
