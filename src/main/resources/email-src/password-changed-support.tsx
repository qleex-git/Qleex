/**
 * PASSWORD_CHANGED — ADMIN recipient (admin.qleex.com sub-site).
 *
 * Routing: LifecycleEmailService.sendPasswordChanged routes admin-Role
 * users to this template instead of the default `password-changed.tsx`.
 *
 * Visual contract — same as otp-login-admin:
 *   - LayoutSupportV2 (light gray bg #fafafa, 3px dark top stripe, white card)
 *   - Plain bold "Qleex" + black "Admin" pill UNDER it
 *   - NO HeroHeading (wordmark already conveys context — redundant)
 *   - Strict utility palette: no gold, no violet accents
 *   - Brick CTA (`mode="brick"` — security alert tone, parallels client)
 *
 * Admin copy emphasizes privileged-access stakes: "Чтобы войти в админ-
 * панель нужен новый пароль" + extra-strong anti-phishing.
 */
import type { ReactNode } from 'react';
import { I18n, Show, Var } from '@qleex/email-components/bridge';
import { LegalFooter } from '@qleex/email-components/components/LegalFooter';
import { Section, Text } from '@react-email/components';
import { LayoutSupportV2 } from './_local/LayoutSupportV2.js';
import { SmallCapsLabel } from './_local/SmallCapsLabel.js';
import { InfoCard, InfoRow } from './_local/InfoCard.js';
import { AntiPhishingBlock } from './_local/AntiPhishingBlock.js';
import { ActionLinks } from './_local/ActionLinks.js';
import { ButtonV2 } from './_local/ButtonV2.js';
import { colorsV2, spacingV2 } from './_local/tokensV2.js';

const subheadSectionStyle = {
  backgroundColor: colorsV2.surfaceCard,
  padding: `0 ${spacingV2.cardPadding} 24px ${spacingV2.cardPadding}`,
  textAlign: 'center' as const,
} as const;

const subheadTextStyle = {
  margin: 0,
  fontFamily: "'Inter',sans-serif",
  fontSize: '14px',
  lineHeight: '22px',
  color: '#6B5F85',
} as const;

const subheadStrongStyle = {
  color: colorsV2.dark,
  fontWeight: 600 as const,
} as const;

const ctaWrapperStyle = {
  backgroundColor: colorsV2.surfaceCard,
  padding: `8px ${spacingV2.cardPadding} 32px ${spacingV2.cardPadding}`,
  textAlign: 'center' as const,
} as const;

export default function PasswordChangedSupport(): ReactNode {
  return (
    <LayoutSupportV2 lang="ru">
      <SmallCapsLabel paddingTop="24px" paddingBottom="16px">
        <I18n k="passwordChangedSupport.smallCapsLabel" />
      </SmallCapsLabel>

      <Show when="accountEmail">
        <Section style={subheadSectionStyle} className="qleex-card">
          <Text style={subheadTextStyle} className="qleex-text-secondary">
            <I18n k="passwordChangedSupport.forAccount" />{' '}
            <strong className="qleex-text-bright" style={subheadStrongStyle}>
              <Var k="accountEmail" />
            </strong>
          </Text>
        </Section>
      </Show>

      <InfoCard>
        <InfoRow label={<I18n k="security.when" />} value={<Var k="changedAt" />} />
        <Show when="requesterContext">
          <InfoRow
            label={<I18n k="security.from" />}
            value={<Var k="requesterContext" />}
            last
          />
        </Show>
      </InfoCard>

      <Section style={ctaWrapperStyle} className="qleex-card">
        <ButtonV2
          href={'[[${ctaUrl}]]'}
          label={'[[${ctaLabel}]]'}
          mode="brick"
          width={280}
        />
      </Section>

      <AntiPhishingBlock
        title={<I18n k="passwordChangedSupport.antiPhishingTitle" />}
        body={<I18n k="passwordChangedSupport.antiPhishingBody" />}
      />

      <Show when="changePasswordUrl">
        <ActionLinks
          prompt={'[[#{passwordChangedSupport.notYou}]]'}
          action1Label={'[[#{passwordChangedSupport.changePassword}]]'}
          action1Href={'[[${changePasswordUrl}]]'}
          action2Label={'[[#{passwordChangedSupport.blockDevice}]]'}
          action2Href={'[[${blockDeviceUrl}]]'}
        />
      </Show>

      <LegalFooter />
    </LayoutSupportV2>
  );
}
