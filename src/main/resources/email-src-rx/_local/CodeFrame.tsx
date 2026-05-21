/**
 * CodeFrame — gold-on-lavender container for OTP codes, booking refs, etc.
 *
 * v2k canonical implementation. Uses the cellspacing="2" trick:
 *  - Outer <td bgcolor=#D4AF37> creates the gold "frame"
 *  - Inner <table cellspacing="2"> creates a 2px gap on all 4 sides
 *  - Inner <td bgcolor=#F4EFFA> is the lavender substrate
 *
 * Why this technique and NOT alternatives:
 *  - border + border-radius      → Outlook squares the corners, border breaks at radii
 *  - padding:2px on outer td     → vertical sides collapse on hires displays + Outlook
 *  - 3-row table (top/mid/bot)   → 2px-wide vertical cells collapse on Gmail web
 *
 * The cellspacing attribute is part of the HTML 4 table model — supported in
 * every email client back to Outlook 2007 Word renderer. Gold reliably shows
 * through the 2px gap on all 4 sides.
 *
 * Dark mode: outer cell has class qleex-frame-gold, inner has qleex-tile.
 * LayoutV2's inlined <style> contains the boosted-specificity overrides
 * (0,2,1) needed to beat .qleex-card td (0,1,1). Without them the inner cell
 * gets the card-dark #221b34 and you lose the lavender substrate (bug fixed
 * 2026-05-21 — see email-v2k-motif.md).
 *
 * Tabular numbers via `font-variant-numeric:tabular-nums` + font-feature 'tnum'
 * — digits render with uniform width so the code doesn't "dance".
 */
import type { ReactNode } from 'react';
import { Section } from '@react-email/components';
import { colorsV2, spacingV2 } from './tokensV2.js';

interface CodeFrameProps {
  /** Code value — should be a Var bridge or literal digits. NO entities/spans inside. */
  children: ReactNode;
  /** Inner padding override (default '44px 16px'). */
  innerPadding?: string;
}

const wrapperStyle = {
  backgroundColor: colorsV2.surfaceCard,
  padding: `8px ${spacingV2.cardPadding} 16px ${spacingV2.cardPadding}`,
} as const;

const outerFrameTdStyle = {
  backgroundColor: colorsV2.gradientEnd, // #D4AF37
  borderRadius: '20px',
  lineHeight: 0,
  fontSize: 0,
} as const;

const innerTileTdStyle = (padding: string) =>
  ({
    backgroundColor: colorsV2.violetTile, // #F4EFFA
    borderRadius: '18px',
    padding,
    textAlign: 'center' as const,
  }) as const;

const digitStyle = {
  margin: 0,
  fontFamily: "'Lora',Georgia,'Times New Roman',serif",
  fontSize: '46px',
  lineHeight: '56px',
  fontWeight: 600 as const,
  letterSpacing: '0.20em',
  color: colorsV2.violetCode,
  textAlign: 'center' as const,
  fontVariantNumeric: 'tabular-nums' as const,
  fontFeatureSettings: '"tnum"',
} as const;

export function CodeFrame({ children, innerPadding = '44px 16px' }: CodeFrameProps) {
  return (
    <Section style={wrapperStyle} className="qleex-card">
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
              bgcolor={colorsV2.gradientEnd}
              className="qleex-frame-gold"
              style={outerFrameTdStyle}
            >
              {/* cellspacing=2 produces a 2px gold gap on all 4 sides */}
              <table width="100%" border={0} cellPadding={0} cellSpacing={2} role="presentation">
                <tbody>
                  <tr>
                    <td
                      bgcolor={colorsV2.violetTile}
                      className="qleex-tile"
                      style={innerTileTdStyle(innerPadding)}
                      align="center"
                    >
                      <p className="qleex-text qleex-text-mso qleex-tnum qleex-tile-digit" style={digitStyle}>
                        {children}
                      </p>
                    </td>
                  </tr>
                </tbody>
              </table>
            </td>
          </tr>
        </tbody>
      </table>
    </Section>
  );
}
