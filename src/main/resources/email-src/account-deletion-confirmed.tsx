/**
 * ACCOUNT_DELETION_CONFIRMED email — v2k motif.
 * Last email a user will ever receive; NO CTA — account is gone.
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

const recoverySectionStyle = {
  backgroundColor: colorsV2.surfaceCard,
  padding: `16px ${spacingV2.cardPadding} 48px ${spacingV2.cardPadding}`,
  textAlign: 'center' as const,
} as const;

const recoveryTextStyle = {
  margin: 0,
  fontFamily: "'Inter',sans-serif",
  fontSize: '13px',
  lineHeight: '20px',
  color: '#6E6188',
} as const;

export default function AccountDeletionConfirmed(): ReactNode {
  return (
    <LayoutV2 lang="ru">
      <SmallCapsLabel>
        <I18n k="accountDeletionConfirmed.smallCapsLabel" />
      </SmallCapsLabel>

      <HeroHeading>
        <I18n k="accountDeletionConfirmed.heading" />
      </HeroHeading>

      <Section style={subheadSectionStyle} className="qleex-card">
        <Text style={subheadTextStyle} className="qleex-text-secondary">
          <I18n k="accountDeletionConfirmed.intro" />
        </Text>
      </Section>

      <InfoCard>
        <InfoRow
          label={<I18n k="accountDeletion.requestedAt" />}
          value={<Var k="requestedAt" />}
        />
        <InfoRow
          label={<I18n k="accountDeletion.deletedAt" />}
          value={<Var k="deletedAt" />}
          last
        />
      </InfoCard>

      <Section style={recoverySectionStyle} className="qleex-card">
        <Text style={recoveryTextStyle} className="qleex-mute">
          <Var k="recoveryWindowText" />
        </Text>
      </Section>

      <LegalFooter />
    </LayoutV2>
  );
}
