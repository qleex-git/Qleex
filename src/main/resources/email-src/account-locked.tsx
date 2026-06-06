/**
 * ACCOUNT_LOCKED email — v2k motif with brick CTA.
 *
 * Security alert sent the moment a staff account hits the failed-login
 * threshold. Mirrors `password-changed` shape: `TRANSACTIONAL_UNTRACKED`,
 * sync send, brick (destructive-recovery) CTA.
 *
 * **Anti-calibration constraint** (preserved from MJML): the email does NOT
 * carry the failed-attempt count or remaining-attempt budget. That would
 * help an attacker calibrate the lockout policy via crafted brute-force
 * timing. We surface only the unlock time + a recovery CTA.
 *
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
import { ButtonV2 } from './_local/ButtonV2.js';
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

const ctaSectionStyle = {
  backgroundColor: colorsV2.surfaceCard,
  padding: `24px ${spacingV2.cardPadding} 48px ${spacingV2.cardPadding}`,
  textAlign: 'center' as const,
} as const;

export default function AccountLocked(): ReactNode {
  return (
    <LayoutV2 lang="ru">
      <SmallCapsLabel>
        <I18n k="accountLocked.smallCapsLabel" />
      </SmallCapsLabel>

      <HeroHeading>
        <I18n k="accountLocked.heading" />
      </HeroHeading>

      <Section style={subheadSectionStyle} className="qleex-card">
        <Text style={subheadTextStyle} className="qleex-text-secondary">
          <I18n k="accountLocked.intro" />
        </Text>
      </Section>

      <InfoCard>
        <InfoRow
          label={<I18n k="security.unlockAt" />}
          value={<Var k="lockedUntil" />}
          last
        />
      </InfoCard>

      <Section style={ctaSectionStyle} className="qleex-card">
        <ButtonV2
          href={'[[${ctaUrl}]]'}
          label={'[[${ctaLabel}]]'}
          mode="brick"
          width={260}
        />
      </Section>

      <LegalFooter />
    </LayoutV2>
  );
}
