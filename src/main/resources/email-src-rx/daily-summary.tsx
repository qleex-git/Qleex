/**
 * DAILY_SUMMARY — ADR 0012 Wave 3.4 port.
 *
 * Sent to master at 07:00-07:04 local time. Variable-length booking list.
 *
 * **Iteration approach**: the bookings list uses Thymeleaf `th:each` with
 * iteration status `bStat`, conditionally styling the row separator based
 * on `bStat.last`. This combo (status variable + conditional th:style)
 * exceeds my bridge primitives — `<Each>` doesn't expose the status var
 * and a generic conditional style attribute isn't supported. So this
 * template emits the iteration block as raw HTML via dangerouslySetInnerHTML
 * on a `<span>` wrapper (same approach as Button.tsx's MSO VML). It still
 * goes through the Thymeleaf-bridge post-process (which leaves the
 * `th:each` + `th:style` attributes intact because they don't match any
 * bridge sentinel).
 *
 * **Raw bridge inside iteration**: per-row fields (`b.time`, `b.bookingNumber`,
 * `b.serviceName`, `b.clientLine`) are pre-HTML-escaped server-side in
 * NotificationContentBuilder.buildDailySummaryEmail — that's the single
 * source of escape. The template uses Thymeleaf `[(${...})]` RAW form to
 * pass through.
 */
import { Section, Text } from '@react-email/components';
import type { ReactNode } from 'react';
import { Show, TH, Var } from '@qleex/email-components/bridge';
import { Button } from '@qleex/email-components/components/Button';
import { Header } from '@qleex/email-components/components/Header';
import { Layout } from '@qleex/email-components/components/Layout';
import { LegalFooter } from '@qleex/email-components/components/LegalFooter';
import { colors, layout } from '@qleex/email-components/tokens';

const cardStyle = { backgroundColor: colors.surfaceCard, padding: layout.cardPadding } as const;
const cardSlimStyle = { backgroundColor: colors.surfaceCard, padding: `0 ${layout.cardPadding} 8px ${layout.cardPadding}` } as const;
const cardBottomStyle = { backgroundColor: colors.surfaceCard, padding: `16px ${layout.cardPadding} 32px ${layout.cardPadding}` } as const;
const headingStyle = { color: colors.dark, fontSize: '22px', lineHeight: '30px', fontWeight: 600, margin: '0 0 8px 0', fontFamily: "'Lora', Georgia, 'Times New Roman', serif" } as const;
const introStyle = { color: colors.textSecondary, fontSize: '15px', lineHeight: '22px', margin: '0 0 12px 0' } as const;
const countTextStyle = { color: colors.dark, fontSize: '15px', lineHeight: '22px', fontWeight: 600, margin: '0 0 4px 0' } as const;
const firstHintStyle = { color: colors.textMutedHover, fontSize: '14px', lineHeight: '20px', margin: 0 } as const;
const bookingsBoxStyle = {
  backgroundColor: colors.surfaceAccentAlt,
  borderRadius: '14px',
  padding: '16px 20px',
} as const;
const rowsContainerStyle = {
  color: colors.dark, fontSize: '14px', lineHeight: '22px', margin: 0,
} as const;

// Raw iteration block — passes through to Thymeleaf at render time. The
// `th:each` + conditional `th:style` are not consumed by the bridge
// post-process (those substitutions only match `<th-block data-th-*>`
// patterns); native Spring Thymeleaf evaluates them.
//
// Colours come from `colors.*` (build-time constants, NOT user input — safe
// to interpolate into the dangerouslySetInnerHTML string). The row-divider
// `#E8DFF5` is template-local (slightly darker than `colors.borderRest`
// `#F0ECF5`) so it stays inline; MJML baseline at daily-summary.mjml:69 uses
// the same literal.
const ITERATION_HTML = `<div th:each="b, bStat : \${bookings}" th:style="\${bStat.last} ? 'padding: 6px 0;' : 'padding: 6px 0; border-bottom: 1px solid #E8DFF5;'"><span style="color: ${colors.violet}; font-weight: 600;">[(\${b.time})]</span><span style="color: ${colors.textMuted};"> · [(\${b.bookingNumber})]</span><br><span style="color: ${colors.dark};">[(\${b.serviceName})]</span><br><span style="color: ${colors.textMutedHover}; font-size: 13px;">[(\${b.clientLine})]</span></div>`;

export default function DailySummary(): ReactNode {
  return (
    <Layout lang="ru">
      <Header />
      <Section style={cardStyle} className="qleex-card">
        <Text style={headingStyle} className="qleex-display qleex-text"><Var k="heading" /></Text>
        <Text style={introStyle} className="qleex-text-secondary"><Var k="intro" /></Text>
        <Text style={countTextStyle} className="qleex-text"><Var k="bookingCountText" /></Text>
        <Show when="firstBookingHint">
          <Text style={firstHintStyle} className="qleex-text-secondary"><Var k="firstBookingHint" /></Text>
        </Show>
      </Section>
      <Section style={cardSlimStyle} className="qleex-card">
        <div style={bookingsBoxStyle}>
          <Text style={rowsContainerStyle} className="qleex-text">
            <span dangerouslySetInnerHTML={{ __html: ITERATION_HTML }} />
          </Text>
        </div>
      </Section>
      <Section style={cardBottomStyle} className="qleex-card">
        <Button href={TH.attr('ctaUrl')} label={`[[\${ctaLabel}]]`} width={220} />
      </Section>
      <LegalFooter />
    </Layout>
  );
}
