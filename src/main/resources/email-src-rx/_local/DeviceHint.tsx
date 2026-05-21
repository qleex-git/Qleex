/**
 * DeviceHint — single muted line with device · location · time.
 * Used in security emails as a low-key trust signal (GitHub / Mercury pattern).
 *
 * Example body: "iPhone · Москва · 21 мая 2026, 14:32" — typically composed
 * by the backend as a single pre-formatted string Var.
 *
 * Inter 11px, color #9C8FB8, letter-spacing 0.06em. Class qleex-mute inherits
 * dark-mode color from the LayoutV2 inlined <style>.
 *
 * Part of v2k motif. See `email-v2k-motif.md`.
 */
import type { ReactNode } from 'react';
import { Section, Text } from '@react-email/components';
import { colorsV2, spacingV2 } from './tokensV2.js';

interface DeviceHintProps {
  children: ReactNode;
}

const sectionStyle = {
  backgroundColor: colorsV2.surfaceCard,
  padding: `0 ${spacingV2.cardPadding} 8px ${spacingV2.cardPadding}`,
  textAlign: 'center' as const,
} as const;

const lineStyle = {
  margin: 0,
  fontFamily: "'Inter',-apple-system,BlinkMacSystemFont,sans-serif",
  fontSize: '11px',
  lineHeight: '16px',
  color: '#9C8FB8',
  letterSpacing: '0.06em',
} as const;

export function DeviceHint({ children }: DeviceHintProps) {
  return (
    <Section style={sectionStyle} className="qleex-card">
      <Text style={lineStyle} className="qleex-mute">
        {children}
      </Text>
    </Section>
  );
}
