/**
 * HeroHeading — Lora 600 normal, 32px / 40px line-height, dark #1A1625,
 * letter-spacing -0.015em. One-line headline below SmallCapsLabel.
 *
 * Examples: "Войдите в Qleex", "Бронь подтверждена", "Запись через 1 час".
 *
 * Part of v2k motif. See `email-v2k-motif.md` in agent memory.
 */
import type { ReactNode } from 'react';
import { Section, Text } from '@react-email/components';
import { colorsV2, spacingV2 } from './tokensV2.js';

interface HeroHeadingProps {
  children: ReactNode;
  /** Bottom padding override (default 8px — typical when a subhead follows). */
  paddingBottom?: string;
}

const sectionStyle = (paddingBottom: string) =>
  ({
    backgroundColor: colorsV2.surfaceCard,
    padding: `12px ${spacingV2.cardPadding} ${paddingBottom} ${spacingV2.cardPadding}`,
    textAlign: 'center' as const,
  }) as const;

const headingStyle = {
  margin: 0,
  fontFamily: "'Lora',Georgia,'Times New Roman',serif",
  fontSize: '32px',
  lineHeight: '40px',
  fontWeight: 600 as const,
  letterSpacing: '-0.015em',
  color: colorsV2.dark,
} as const;

export function HeroHeading({ children, paddingBottom = '8px' }: HeroHeadingProps) {
  return (
    <Section style={sectionStyle(paddingBottom)} className="qleex-card">
      <Text style={headingStyle} className="qleex-text">
        {children}
      </Text>
    </Section>
  );
}
