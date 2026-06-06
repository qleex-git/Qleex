/**
 * EMAIL_CHANGED_CONFIRMED email — v2k motif. Final confirmation to BOTH
 * old + new addresses. Operational closure (NOT a security alert).
 * Composes from primitives in `_local/`. See `email-v2k-motif.md`.
 */
import type { ReactNode } from 'react';
import { I18n, Var } from '@qleex/email-components/bridge';
import { LegalFooter } from '@qleex/email-components/components/LegalFooter';
import { Section, Text } from '@react-email/components';
import { LayoutV2 } from './_local/LayoutV2.js';
import { SmallCapsLabel } from './_local/SmallCapsLabel.js';
import { HeroHeading } from './_local/HeroHeading.js';
import { InfoCard, InfoRow } from './_local/InfoCard.js';
import { colorsV2, spacingV2 } from './_local/tokensV2.js';

const subheadSectionStyle = {
  backgroundColor: colorsV2.surfaceCard,
  padding: `0 ${spacingV2.cardPadding} 32px ${spacingV2.cardPadding}`,
  textAlign: 'center' as const,
} as const;

const subheadTextStyle = {
  margin: 0,
  fontFamily: "'Inter',sans-serif",
  fontSize: '15px',
  lineHeight: '22px',
  color: '#6B5F85',
} as const;

const newEmailSpanStyle = {
  color: colorsV2.violet,
  fontWeight: 600 as const,
} as const;

const helpSectionStyle = {
  backgroundColor: colorsV2.surfaceCard,
  padding: `16px ${spacingV2.cardPadding} 48px ${spacingV2.cardPadding}`,
  textAlign: 'center' as const,
} as const;

const helpTextStyle = {
  margin: 0,
  fontFamily: "'Inter',sans-serif",
  fontSize: '13px',
  lineHeight: '20px',
  color: '#6E6188',
} as const;

export default function EmailChangedConfirmed(): ReactNode {
  return (
    <LayoutV2 lang="ru">
      <SmallCapsLabel>
        <I18n k="emailChangedConfirmed.smallCapsLabel" />
      </SmallCapsLabel>

      <HeroHeading>
        <I18n k="emailChangedConfirmed.heading" />
      </HeroHeading>

      <Section style={subheadSectionStyle} className="qleex-card">
        <Text style={subheadTextStyle} className="qleex-text-secondary">
          <I18n k="emailChangedConfirmed.intro" />
        </Text>
      </Section>

      <InfoCard>
        <InfoRow label={<I18n k="emailChange.from" />} value={<Var k="oldEmail" />} />
        <InfoRow
          label={<I18n k="emailChange.to" />}
          value={
            <span style={newEmailSpanStyle} className="qleex-action-link">
              <Var k="newEmail" />
            </span>
          }
        />
        <InfoRow label={<I18n k="security.when" />} value={<Var k="changedAt" />} last />
      </InfoCard>

      <Section style={helpSectionStyle} className="qleex-card">
        <Text style={helpTextStyle} className="qleex-mute">
          <I18n k="emailChange.confirmedHelp" />
        </Text>
      </Section>

      <LegalFooter />
    </LayoutV2>
  );
}
