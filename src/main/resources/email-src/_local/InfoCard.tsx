/**
 * InfoCard — lavender tile substrate with label/value rows.
 *
 * Visual: same #F4EFFA "qleex-tile" substrate as the inner of CodeFrame, but
 * with structured label+value rows instead of large digits. Used for security
 * detail blocks (device, location, when) and lightweight informational cards.
 *
 * API: <InfoCard><InfoRow label=… value=… /><InfoRow … /></InfoCard>.
 * The children-based API lets callers Show-gate individual rows via the
 * bridge (Thymeleaf-time conditional rendering) — important for security
 * emails where some fields (e.g. requesterContext) are optional.
 *
 * Why a separate primitive (and not a gold-framed CodeFrame): the gold frame
 * in v2k is reserved for codes / identifiers the user must read or copy. Info
 * cards are secondary trust-context — softer lavender-only is right.
 *
 * Dark mode: class `qleex-tile` hooks the boosted-specificity override in
 * LayoutV2 (0,2,1 to beat .qleex-card td at 0,1,1) so the bg flips to
 * #2A2240 instead of inheriting the card-dark #221b34.
 *
 * Part of v2k motif. See `email-v2k-motif.md`.
 */
import type { ReactNode } from 'react';
import { Section } from '@react-email/components';
import { colorsV2, spacingV2 } from './tokensV2.js';

interface InfoCardProps {
  children: ReactNode;
  paddingTop?: string;
  paddingBottom?: string;
}

interface InfoRowProps {
  label: ReactNode;
  value: ReactNode;
  /** When true, removes the trailing 14px margin so the row hugs the bottom of the tile. */
  last?: boolean;
}

const wrapperStyle = (paddingTop: string, paddingBottom: string) =>
  ({
    backgroundColor: colorsV2.surfaceCard,
    padding: `${paddingTop} ${spacingV2.cardPadding} ${paddingBottom} ${spacingV2.cardPadding}`,
  }) as const;

const tileTdStyle = {
  backgroundColor: colorsV2.violetTile,
  borderRadius: '18px',
  padding: '24px 28px',
} as const;

const rowLabelStyle = {
  margin: 0,
  fontFamily: "'Inter',-apple-system,BlinkMacSystemFont,sans-serif",
  fontSize: '11px',
  lineHeight: '14px',
  fontWeight: 700 as const,
  color: colorsV2.goldCap,
  letterSpacing: '0.18em',
  textTransform: 'uppercase' as const,
} as const;

const rowValueStyle = {
  margin: '4px 0 0 0',
  fontFamily: "'Inter',sans-serif",
  fontSize: '15px',
  lineHeight: '22px',
  color: colorsV2.dark,
  fontWeight: 500 as const,
} as const;

const rowWrapStyle = {
  paddingBottom: '14px',
} as const;

const rowWrapEndStyle = {
  paddingBottom: 0,
} as const;

export function InfoRow({ label, value, last = false }: InfoRowProps) {
  return (
    <div style={last ? rowWrapEndStyle : rowWrapStyle}>
      <p style={rowLabelStyle} className="qleex-gold-cap">
        {label}
      </p>
      <p style={rowValueStyle} className="qleex-text-bright">
        {value}
      </p>
    </div>
  );
}

export function InfoCard({ children, paddingTop = '8px', paddingBottom = '24px' }: InfoCardProps) {
  return (
    <Section style={wrapperStyle(paddingTop, paddingBottom)} className="qleex-card">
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
              style={tileTdStyle}
            >
              {children}
            </td>
          </tr>
        </tbody>
      </table>
    </Section>
  );
}
