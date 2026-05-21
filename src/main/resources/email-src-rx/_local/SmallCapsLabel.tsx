/**
 * SmallCapsLabel — gold #B8960C small-caps label, Inter 11px weight 700,
 * letter-spacing 0.32em uppercase. Editorial section header.
 *
 * Examples: "КОД ВХОДА", "БРОНИРОВАНИЕ", "ВАШ ЧЕК", "ДОБРО ПОЖАЛОВАТЬ".
 *
 * Part of v2k motif. See `email-v2k-motif.md` in agent memory.
 */
import type { ReactNode } from 'react';
import { Section, Text } from '@react-email/components';
import { colorsV2, spacingV2 } from './tokensV2.js';

interface SmallCapsLabelProps {
  children: ReactNode;
  /** Top padding override (default 48px to give breathing room above hero). */
  paddingTop?: string;
  /** Bottom padding override (default 12px). */
  paddingBottom?: string;
}

const sectionStyle = (paddingTop: string, paddingBottom: string) =>
  ({
    backgroundColor: colorsV2.surfaceCard,
    padding: `${paddingTop} ${spacingV2.cardPadding} ${paddingBottom} ${spacingV2.cardPadding}`,
    textAlign: 'center' as const,
  }) as const;

const labelStyle = {
  margin: 0,
  fontFamily: "'Inter',-apple-system,BlinkMacSystemFont,sans-serif",
  fontSize: '11px',
  lineHeight: '14px',
  fontWeight: 700 as const,
  color: colorsV2.goldCap,
  letterSpacing: '0.32em',
  textTransform: 'uppercase' as const,
} as const;

export function SmallCapsLabel({
  children,
  paddingTop = '48px',
  paddingBottom = '12px',
}: SmallCapsLabelProps) {
  return (
    <Section style={sectionStyle(paddingTop, paddingBottom)} className="qleex-card">
      <Text style={labelStyle} className="qleex-gold-cap">
        {children}
      </Text>
    </Section>
  );
}
