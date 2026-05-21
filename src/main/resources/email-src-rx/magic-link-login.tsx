/**
 * MAGIC_LINK_LOGIN email — v2k canonical motif (ported 2026-05-21).
 *
 * Passwordless sign-in. Stand-alone signed link with TTL ~10 min. The CTA
 * IS the primary action — pressing it logs the user in. Uses brand violet
 * (positive routine action, not a security alert).
 *
 * Engine: TRANSACTIONAL_UNTRACKED (set by LifecycleEmailService). Open/click
 * tracking on a sign-in link would leak a per-recipient sign-in trail to
 * Postbox regardless of ANALYTICS consent.
 *
 * Thymeleaf model (set by LifecycleEmailService):
 *   subject, previewText                     — i18n-resolved upstream
 *                                              previewText should hint at the
 *                                              passwordless action (no code to
 *                                              autofill since this is a link).
 *   loginUrl, ctaLabel                       — signed magic-link URL + button label
 *   ttlText                                  — "Ссылка действует 10 минут"
 *   accountEmail            (NEW)            — masked "a***@gmail.com" (optional)
 *   deviceLabel             (NEW)            — pre-formatted device/location/time
 *   changePasswordUrl, blockDeviceUrl (NEW)  — Mercury-style "Not you?" links
 *   requesterContext (legacy, kept compat)   — older callers may still set this;
 *                                              DeviceHint pulls from deviceLabel
 *                                              first, falls back to requesterContext.
 *   reasonForReceipt, manageUrl, …           — footer-common
 */
import type { ReactNode } from 'react';
import { I18n, Show, Var } from '@qleex/email-components/bridge';
import { LegalFooter } from '@qleex/email-components/components/LegalFooter';
import { Section, Text } from '@react-email/components';
import { LayoutV2 } from './_local/LayoutV2.js';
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

export default function MagicLinkLogin(): ReactNode {
  return (
    <LayoutV2 lang="ru">
      <SmallCapsLabel>
        <I18n k="magicLinkLogin.smallCapsLabel" />
      </SmallCapsLabel>

      <HeroHeading>
        <I18n k="magicLinkLogin.heading" />
      </HeroHeading>

      <Show when="accountEmail">
        <Section style={subheadSectionStyle} className="qleex-card">
          <Text style={subheadTextStyle} className="qleex-text-secondary">
            <I18n k="magicLinkLogin.forAccount" />{' '}
            <strong className="qleex-text-bright" style={subheadStrongStyle}>
              <Var k="accountEmail" />
            </strong>
          </Text>
        </Section>
      </Show>

      {/* Brand-violet pill — the link IS the action. */}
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
        title={<I18n k="magicLinkLogin.antiPhishingTitle" />}
        body={<I18n k="magicLinkLogin.antiPhishingBody" />}
      />

      <Show when="deviceLabel">
        <DeviceHint>
          <Var k="deviceLabel" />
        </DeviceHint>
      </Show>

      <Show when="changePasswordUrl">
        <ActionLinks
          prompt={'[[#{magicLinkLogin.notYou}]]'}
          action1Label={'[[#{magicLinkLogin.changePassword}]]'}
          action1Href={'[[${changePasswordUrl}]]'}
          action2Label={'[[#{magicLinkLogin.blockDevice}]]'}
          action2Href={'[[${blockDeviceUrl}]]'}
        />
      </Show>

      <LegalFooter />
    </LayoutV2>
  );
}
