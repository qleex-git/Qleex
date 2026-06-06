/**
 * ActionLinks — security email "Not you?" prompt with two action links.
 *
 * Renders: "Не вы? <action1> · <action2>".
 *
 * Links carry the qleex-action-link class so LayoutV2's dark-mode override
 * boosts them from violet #7C3AED to lavender #C4B5FD (readable on the
 * dark card bg). Without that class the violet links become invisible in
 * dark mode (bug discovered 2026-05-21).
 *
 * Used in: otp-login, magic-link-login, new-device-login, password-changed,
 * email-change-alert.
 *
 * Part of v2k motif. See `email-v2k-motif.md`.
 */
import { Section, Text } from '@react-email/components';
import { colorsV2, spacingV2 } from './tokensV2.js';

interface ActionLinksProps {
  /** Lead phrase, e.g. "Не вы?". */
  prompt: string;
  action1Label: string;
  action1Href: string;
  action2Label: string;
  action2Href: string;
  /** Bottom padding override (default 48px — usually the last content block). */
  paddingBottom?: string;
}

const sectionStyle = (paddingBottom: string) =>
  ({
    backgroundColor: colorsV2.surfaceCard,
    padding: `0 ${spacingV2.cardPadding} ${paddingBottom} ${spacingV2.cardPadding}`,
    textAlign: 'center' as const,
  }) as const;

const lineStyle = {
  margin: 0,
  fontFamily: "'Inter',sans-serif",
  fontSize: '12px',
  lineHeight: '18px',
  color: '#6E6188',
} as const;

const linkStyle = {
  color: colorsV2.gradientStart, // #7C3AED — overridden in dark via qleex-action-link
  textDecoration: 'underline',
} as const;

export function ActionLinks({
  prompt,
  action1Label,
  action1Href,
  action2Label,
  action2Href,
  paddingBottom = '48px',
}: ActionLinksProps) {
  return (
    <Section style={sectionStyle(paddingBottom)} className="qleex-card">
      <Text style={lineStyle} className="qleex-mute">
        {prompt}{' '}
        <a
          className="qleex-action-link"
          href={action1Href}
          style={linkStyle}
          target="_blank"
          rel="noopener noreferrer"
        >
          {action1Label}
        </a>
        {' · '}
        <a
          className="qleex-action-link"
          href={action2Href}
          style={linkStyle}
          target="_blank"
          rel="noopener noreferrer"
        >
          {action2Label}
        </a>
      </Text>
    </Section>
  );
}
