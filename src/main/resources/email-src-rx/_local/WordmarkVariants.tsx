/**
 * Audience-specific wordmark variants for the v2k email header.
 *
 * Mirrors qleex-web auth-page brand treatment per audience (verified 2026-05-22
 * against `~/Documents/projects/qleex-web/src/features/auth/{Master,Admin,Support}AuthPage.tsx`):
 *   - Client  → "Qleex"                  (violet→gold gradient, default)
 *   - Master  → "Qleex" + gold "Pro"     (badge mirrors web's gold Master pill)
 *   - Admin   → "Qleex" + "АДМИНИСТРИРОВАНИЕ"  (uppercase tracked subtitle)
 *   - Support → "Qleex Support" + "Панель поддержки"
 *
 * Why one file: variants share enough markup that splitting would duplicate
 * Outlook-fallback gymnastics. Each component returns a single ReactNode meant
 * to slot directly into LayoutV2's `wordmark` prop.
 *
 * Outlook compatibility: the gold "Pro" badge uses `background-image` for the
 * gradient + `background-color: #D4AF37` solid fallback. Word renderer strips
 * background-image, sees the solid gold — still readable and on-brand.
 */
import type { ReactNode } from 'react';
import { GradientText } from './GradientText.js';
import { colorsV2, typographyV2 } from './tokensV2.js';

const wordmarkTextStyle = {
  ...typographyV2.wordmark,
  margin: 0,
  display: 'inline-block' as const,
};

const subtitleStyle = {
  fontFamily: "'Inter', -apple-system, BlinkMacSystemFont, 'Helvetica Neue', Helvetica, Arial, sans-serif",
  fontSize: '12px',
  lineHeight: '18px',
  margin: '8px 0 0 0',
  color: '#6E6188',
};

export function WordmarkClient(): ReactNode {
  return <GradientText style={wordmarkTextStyle}>Qleex</GradientText>;
}

export function WordmarkPro(): ReactNode {
  // 2026-05-22 v2: mirrors MasterAuthPage.tsx:349-356 exactly (sign-off
  // shifted from "MasterSidebar daily-use" to "Master auth-page" because
  // the LayoutMasterV2 dark theme is anchored to that auth design).
  //
  // Auth-page source:
  //   <span class="font-display text-[30px] font-bold text-white">Qleex</span>
  //   <span class="rounded-md px-2 py-0.5 text-[11px] font-bold uppercase tracking-wider"
  //         style="background: linear-gradient(135deg, var(--raw-gold) 0%, #F0D78C 100%);
  //                color: #1A1625">Master</span>
  //
  // Email port: "Qleex" stays Lora 32px (matches client wordmark scale, not
  // 30px — emails read at arm's length). Pill geometry copied verbatim:
  // rounded-md 6px, padding 2px 8px, 11px bold uppercase, 0.05em tracking,
  // gold gradient bg, dark text. Outlook MSO sees solid #D4AF37 fallback.
  const wordmarkWhiteStyle = {
    ...typographyV2.wordmark,
    color: '#FFFFFF',
    margin: 0,
    display: 'inline-block' as const,
  };
  const badgeStyle = {
    display: 'inline-block' as const,
    backgroundColor: colorsV2.gradientEnd, // #D4AF37 — Outlook solid gold fallback
    backgroundImage: `linear-gradient(135deg, ${colorsV2.gradientEnd} 0%, #F0D78C 100%)`,
    color: '#1A1625',
    fontFamily: "'Inter', -apple-system, BlinkMacSystemFont, 'Helvetica Neue', Helvetica, Arial, sans-serif",
    fontSize: '11px',
    fontWeight: 700,
    textTransform: 'uppercase' as const,
    letterSpacing: '0.05em',
    padding: '2px 8px',
    borderRadius: '6px',
    marginLeft: '10px',
    verticalAlign: 'middle' as const,
    lineHeight: '14px',
  };
  return (
    <>
      <span style={wordmarkWhiteStyle}>Qleex</span>
      <span style={badgeStyle}>Master</span>
    </>
  );
}

export function WordmarkAdmin(): ReactNode {
  // Plain bold serif — admin.qleex.com uses utility-first treatment (no
  // gradient, dark foreground). For email we use the brand violet so the
  // header still feels like Qleex; subtitle stays uppercase-tracked to mirror
  // the web pattern.
  const adminWordmarkStyle = {
    ...typographyV2.wordmark,
    fontWeight: 700,
    color: '#1A1625', // dark slate-violet — near-black, on-brand
    margin: 0,
    display: 'inline-block' as const,
  };
  const adminSubtitleStyle = {
    ...subtitleStyle,
    fontWeight: 600,
    textTransform: 'uppercase' as const,
    letterSpacing: '0.2em',
    color: '#6E6188',
  };
  return (
    <>
      <div style={adminWordmarkStyle}>Qleex</div>
      <div style={adminSubtitleStyle}>Администрирование</div>
    </>
  );
}

export function WordmarkSupport(): ReactNode {
  // "Qleex Support" — qleex-web pairs this with a headphones icon; in email
  // we drop the icon (no reliable SVG/icon support across mail clients) and
  // keep just the text + subtitle. "Qleex" stays gradient to anchor the brand.
  const supportRowStyle = {
    margin: 0,
    fontFamily: typographyV2.wordmark.fontFamily,
    fontSize: '26px',
    lineHeight: '32px',
    fontWeight: 600,
    display: 'inline-block' as const,
  };
  const supportTextStyle = {
    color: '#1A1625',
    marginLeft: '4px',
  };
  return (
    <>
      <div style={supportRowStyle}>
        <GradientText>Qleex</GradientText>
        <span style={supportTextStyle}>Support</span>
      </div>
      <div style={subtitleStyle}>Панель поддержки</div>
    </>
  );
}
