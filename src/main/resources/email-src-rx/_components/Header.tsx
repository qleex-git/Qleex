/**
 * Brand header — appears at the top of every Qleex email (ADR 0012 Phase 1.2).
 * Mirrors `email-src/_partials/header.mjml`.
 *
 * Image strategy (per ADR 0012 §Image strategy + email-migration-baseline.md
 * §6): hosted URL at qleex.com/email-assets/. CID-attached fallback is a
 * Phase 1 follow-up task (CID wiring prerequisite section in the ADR
 * enumerates the 5 steps; the wiring lives in EmailAttachment.kt +
 * PostboxRawMessageBuilder.kt and is OUT OF SCOPE for the template
 * port itself).
 */
import { Hr, Section } from '@react-email/components';
import type { ReactNode } from 'react';
import { Img } from './Img';
import { colors, layout } from '../_lib/tokens';

const cardStyle = {
  backgroundColor: colors.surfaceCard,
  padding: `24px ${layout.cardPadding} 8px ${layout.cardPadding}`,
} as const;

const dividerCardStyle = {
  backgroundColor: colors.surfaceCard,
  padding: `0 ${layout.cardPadding}`,
} as const;

const dividerStyle = {
  borderTop: `3px solid ${colors.violet}`,
  margin: 0,
} as const;

export function Header(): ReactNode {
  return (
    <>
      <Section style={cardStyle} className="qleex-card">
        <Img
          kind="hosted"
          src="https://qleex.com/email-assets/qleex-logo-violet.png"
          alt="Qleex"
          width={120}
          height={36}
        />
      </Section>
      {/* Brand gradient accent line — violet wins as graceful fallback in
          Outlook 2019 (CSS gradients stripped). */}
      <Section style={dividerCardStyle} className="qleex-card">
        <Hr style={dividerStyle} className="qleex-divider" />
      </Section>
    </>
  );
}
