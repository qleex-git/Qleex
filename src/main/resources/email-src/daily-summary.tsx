/**
 * DAILY_SUMMARY email — v2k motif. Sent to master at 07:00-07:04 local time.
 * Variable-length booking list rendered via raw Thymeleaf `th:each` block.
 *
 * **Iteration approach** (preserved from v1): bridge primitives don't expose
 * iteration status. The per-day list is emitted as raw HTML via
 * dangerouslySetInnerHTML on a `<span>` wrapper — Spring Thymeleaf evaluates
 * the `th:each` natively at render time. Per-row fields are pre-HTML-escaped
 * server-side in NotificationContentBuilder.buildDailySummaryEmail.
 *
 * Composes the rest from primitives in `_local/`. See `email-v2k-motif.md`.
 */
import type { ReactNode } from 'react';
import { I18n, Show, Var } from '@qleex/email-components/bridge';
import { LegalFooter } from '@qleex/email-components/components/LegalFooter';
import { Section, Text } from '@react-email/components';
import { LayoutMasterV2 } from './_local/LayoutMasterV2.js';
import { SmallCapsLabel } from './_local/SmallCapsLabel.js';
import { HeroHeading } from './_local/HeroHeading.js';
import { ButtonV2 } from './_local/ButtonV2.js';
import { colorsV2, spacingV2 } from './_local/tokensV2.js';

const subheadSectionStyle = {
  backgroundColor: colorsV2.surfaceCard,
  padding: `0 ${spacingV2.cardPadding} 16px ${spacingV2.cardPadding}`,
  textAlign: 'center' as const,
} as const;

const subheadTextStyle = {
  margin: 0,
  fontFamily: "'Inter',sans-serif",
  fontSize: '15px',
  lineHeight: '22px',
  color: '#6B5F85',
} as const;

const countSectionStyle = {
  backgroundColor: colorsV2.surfaceCard,
  padding: `0 ${spacingV2.cardPadding} 4px ${spacingV2.cardPadding}`,
  textAlign: 'center' as const,
} as const;

const countTextStyle = {
  margin: 0,
  fontFamily: "'Lora', Georgia, 'Times New Roman', serif",
  fontSize: '22px',
  lineHeight: '30px',
  fontWeight: 600 as const,
  color: colorsV2.dark,
} as const;

const firstHintSectionStyle = {
  backgroundColor: colorsV2.surfaceCard,
  padding: `0 ${spacingV2.cardPadding} 24px ${spacingV2.cardPadding}`,
  textAlign: 'center' as const,
} as const;

const firstHintTextStyle = {
  margin: 0,
  fontFamily: "'Inter',sans-serif",
  fontSize: '14px',
  lineHeight: '20px',
  color: '#6B5F85',
} as const;

const bookingsSectionStyle = {
  backgroundColor: colorsV2.surfaceCard,
  padding: `0 ${spacingV2.cardPadding} 8px ${spacingV2.cardPadding}`,
} as const;

const bookingsTileStyle = {
  backgroundColor: colorsV2.violetTile,
  borderRadius: '18px',
  padding: '16px 24px',
} as const;

const ctaSectionStyle = {
  backgroundColor: colorsV2.surfaceCard,
  padding: `24px ${spacingV2.cardPadding} 48px ${spacingV2.cardPadding}`,
  textAlign: 'center' as const,
} as const;

// Raw iteration block — passes through to Thymeleaf at render time. Per-row
// values pre-escaped server-side. Colors tuned for the dark master Layout
// (daily-summary is master-only, so hardcoding dark values is safe — no
// light-mode branching needed):
//   time     #A78BFA (violet, lighter than brand #7C3AED for dark-bg readability)
//   number   #9C8FB8 (.qleex-mute dark equivalent)
//   service  #FAFAF8 (.qleex-text-bright dark equivalent — white)
//   client   #C7BCDD (.qleex-text-secondary dark equivalent)
//   divider  #1F1A2A (matches the card border / .qleex-divider dark)
const ITERATION_HTML =
  `<div th:each="b, bStat : \${bookings}" th:style="\${bStat.last} ? 'padding: 8px 0;' : 'padding: 8px 0; border-bottom: 1px solid #1F1A2A;'">` +
  `<span style="color: #A78BFA; font-weight: 600;">[(\${b.time})]</span>` +
  `<span style="color: #9C8FB8;"> · [(\${b.bookingNumber})]</span>` +
  `<br>` +
  `<span style="color: #FAFAF8; font-weight: 500;">[(\${b.serviceName})]</span>` +
  `<br>` +
  `<span style="color: #C7BCDD; font-size: 13px;">[(\${b.clientLine})]</span>` +
  `</div>`;

const rowsContainerStyle = {
  margin: 0,
  fontFamily: "'Inter',sans-serif",
  fontSize: '14px',
  lineHeight: '22px',
  color: colorsV2.dark,
} as const;

export default function DailySummary(): ReactNode {
  return (
    <LayoutMasterV2 lang="ru">
      <SmallCapsLabel>
        <I18n k="dailySummary.smallCapsLabel" />
      </SmallCapsLabel>

      <HeroHeading>
        <I18n k="dailySummary.heading" args={['masterName']} />
      </HeroHeading>

      <Section style={subheadSectionStyle} className="qleex-card">
        <Text style={subheadTextStyle} className="qleex-text-secondary">
          <I18n k="dailySummary.intro" />
        </Text>
      </Section>

      <Section style={countSectionStyle} className="qleex-card">
        <Text style={countTextStyle} className="qleex-text-bright">
          <Var k="bookingCountText" />
        </Text>
      </Section>

      <Show when="firstBookingHint">
        <Section style={firstHintSectionStyle} className="qleex-card">
          <Text style={firstHintTextStyle} className="qleex-text-secondary">
            <Var k="firstBookingHint" />
          </Text>
        </Section>
      </Show>

      <Section style={bookingsSectionStyle} className="qleex-card">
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
                style={bookingsTileStyle}
              >
                <Text style={rowsContainerStyle} className="qleex-text-bright">
                  <span dangerouslySetInnerHTML={{ __html: ITERATION_HTML }} />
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
