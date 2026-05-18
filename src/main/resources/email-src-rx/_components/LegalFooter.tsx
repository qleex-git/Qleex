/**
 * Compliance footer — present on EVERY Qleex email (ADR 0012 Phase 1.2).
 * Mirror of `email-src/_partials/legal_footer.mjml`.
 *
 *  - 38-ФЗ ст.18 (RU advertising law) identity disclosure
 *  - 152-ФЗ purpose-of-processing line (reasonForReceipt — auto-injected by
 *    EmailTemplateRenderer from the per-template PurposeCategory)
 *  - RFC 8058 visible Manage / Unsubscribe link
 *  - Legal entity name + INN + OGRN + address (env-bound)
 *  - Support email + privacy + terms links
 *
 * All values come from the runtime Thymeleaf context, populated by
 * `LifecycleEmailService.send` / `BookingEmailSmsNotificationHandler` /
 * `OtpEmailService` from app.legal.* env. Blank values still render a
 * degraded but legally-acceptable footer (38-ФЗ doesn't require a
 * registered юрлицо; pre-registration the footer just shows the support
 * email + privacy + terms).
 */
import { Hr, Link, Section, Text } from '@react-email/components';
import type { ReactNode } from 'react';
import { Hide, I18n, Show, TH, Var } from '../_lib/thymeleaf-bridge';
import { colors, layout } from '../_lib/tokens';

const footerSectionStyle = {
  backgroundColor: colors.surfaceFooter,
  padding: `32px ${layout.cardPadding} 16px ${layout.cardPadding}`,
} as const;

const footerBottomStyle = {
  backgroundColor: colors.surfaceFooter,
  padding: `0 ${layout.cardPadding} ${layout.cardPadding} ${layout.cardPadding}`,
} as const;

const muteText = {
  color: colors.textMuted,
  fontSize: '13px',
  lineHeight: '20px',
  margin: 0,
  padding: 0,
} as const;

const smallText = {
  color: colors.textMuted,
  fontSize: '12px',
  lineHeight: '18px',
  margin: 0,
  padding: 0,
} as const;

const linkStyle = {
  color: colors.violet,
  textDecoration: 'underline',
} as const;

const dividerStyle = {
  borderTop: `1px solid ${colors.borderRest}`,
  margin: '0 0 16px 0',
} as const;

export function LegalFooter(): ReactNode {
  return (
    <>
      <Section style={footerSectionStyle} className="qleex-footer-bg">
        <Text style={muteText} className="qleex-mute">
          <Var k="reasonForReceipt" />
        </Text>
        <Text style={{ ...muteText, paddingBottom: '16px' }} className="qleex-mute">
          <Link href={TH.attr('manageUrl')} style={linkStyle}>
            <Var k="manageLabel" />
          </Link>
        </Text>
      </Section>

      <Section style={footerBottomStyle} className="qleex-footer-bg">
        <Hr style={dividerStyle} className="qleex-divider" />
        {/*
          HTML5 disallows block-level elements inside <p>, and after the
          Thymeleaf-bridge post-process `<th-block>` becomes `<th:block>` —
          treated as block by parsers, causing <p> auto-close. Outlook 2019's
          Word renderer is particularly merciless here. We use plain <div>
          so the Show wrappers nest legally. Brand class still applied.
          (Caught by code-reviewer pass on commit 5f28e14.)
        */}
        <div style={smallText} className="qleex-mute">
          <strong>
            <Var k="legalEntityName" />
          </strong>
          <Show when="legalEntityInn">
            <Var k="legalEntityInn" prefix=" · ИНН " />
          </Show>
          <Show when="legalEntityOgrn">
            <Var k="legalEntityOgrn" prefix=" · ОГРН " />
          </Show>
          <br />
          <Show when="legalEntityAddress">
            <Var k="legalEntityAddress" />
          </Show>
        </div>
        <div style={{ ...smallText, paddingTop: '8px' }} className="qleex-mute">
          <Link href={TH.attr('supportEmail')} style={linkStyle}>
            <Var k="supportEmail" />
          </Link>
          {' · '}
          <Link href={TH.attr('privacyUrl')} style={linkStyle}>
            <I18n k="footer.privacy" />
          </Link>
          {' · '}
          <Link href={TH.attr('termsUrl')} style={linkStyle}>
            <I18n k="footer.terms" />
          </Link>
        </div>
      </Section>
    </>
  );
}
