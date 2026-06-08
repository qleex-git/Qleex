/**
 * MAGIC_LINK_LOGIN — MASTER recipient (master.qleex.com).
 *
 * Master variant of magic-link-login.tsx: LayoutMasterV2 (dark/gold) so a
 * master's passwordless sign-in link is visually distinct from the client one.
 * Routing: MagicLinkEmailService picks this template when requesterContext is
 * MASTER. Same model vars; master-focused copy via magicLinkLoginMaster.* keys.
 *
 * Engine: TRANSACTIONAL_UNTRACKED. Open/click tracking on a sign-in link leaks
 * a per-recipient sign-in trail regardless of ANALYTICS consent.
 */
import type { ReactNode } from 'react';
import { I18n, Show, Var } from '@qleex/email-components/bridge';
import { LegalFooter } from '@qleex/email-components/components/LegalFooter';
import { Section, Text } from '@react-email/components';
import { LayoutMasterV2 } from './_local/LayoutMasterV2.js';
import { SmallCapsLabel } from './_local/SmallCapsLabel.js';
import { HeroHeading } from './_local/HeroHeading.js';
import { AntiPhishingBlock } from './_local/AntiPhishingBlock.js';
import { DeviceHint } from './_local/DeviceHint.js';
import { ActionLinks } from './_local/ActionLinks.js';
import { ButtonV2 } from './_local/ButtonV2.js';
import { colorsV2, spacingV2 } from './_local/tokensV2.js';

const subheadSectionStyle = {
  backgroundColor: colorsV2.surfaceCard,
  padding: `0 ${spacingV2.cardPadding} 36px ${spacingV2.cardPadding}`,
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
  padding: `0 ${spacingV2.cardPadding} 16px ${spacingV2.cardPadding}`,
  textAlign: 'center' as const,
} as const;

const ttlSectionStyle = {
  backgroundColor: colorsV2.surfaceCard,
  padding: `0 ${spacingV2.cardPadding} 32px ${spacingV2.cardPadding}`,
  textAlign: 'center' as const,
} as const;

const ttlTextStyle = {
  margin: 0,
  fontFamily: "'Inter',sans-serif",
  fontSize: '13px',
  lineHeight: '20px',
  color: '#9C8FB8',
} as const;

export default function MagicLinkLoginMaster(): ReactNode {
  return (
    <LayoutMasterV2 lang="ru">
      <SmallCapsLabel>
        <I18n k="magicLinkLoginMaster.smallCapsLabel" />
      </SmallCapsLabel>

      <HeroHeading>
        <I18n k="magicLinkLoginMaster.heading" />
      </HeroHeading>

      <Show when="accountEmail">
        <Section style={subheadSectionStyle} className="qleex-card">
          <Text style={subheadTextStyle} className="qleex-text-secondary">
            <I18n k="magicLinkLoginMaster.forAccount" />{' '}
            <strong className="qleex-text-bright" style={subheadStrongStyle}>
              <Var k="accountEmail" />
            </strong>
          </Text>
        </Section>
      </Show>

      <Section style={ctaWrapperStyle} className="qleex-card">
        <ButtonV2
          href={'[[${loginUrl}]]'}
          label={'[[${ctaLabel}]]'}
          mode="violet"
          width={280}
        />
      </Section>

      <Section style={ttlSectionStyle} className="qleex-card">
        <Text style={ttlTextStyle} className="qleex-mute">
          <Var k="ttlText" />
        </Text>
      </Section>

      <AntiPhishingBlock
        title={<I18n k="magicLinkLoginMaster.antiPhishingTitle" />}
        body={<I18n k="magicLinkLoginMaster.antiPhishingBody" />}
      />

      <Show when="deviceLabel">
        <DeviceHint>
          <Var k="deviceLabel" />
        </DeviceHint>
      </Show>

      <Show when="changePasswordUrl">
        <ActionLinks
          prompt={'[[#{magicLinkLoginMaster.notYou}]]'}
          action1Label={'[[#{magicLinkLogin.changePassword}]]'}
          action1Href={'[[${changePasswordUrl}]]'}
          action2Label={'[[#{magicLinkLogin.blockDevice}]]'}
          action2Href={'[[${blockDeviceUrl}]]'}
        />
      </Show>

      <LegalFooter />
    </LayoutMasterV2>
  );
}
