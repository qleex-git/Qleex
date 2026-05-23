/**
 * Audience-specific wordmark variants for the v2k email header.
 *
 * Mirrors qleex-web auth-page brand treatment per audience (verified 2026-05-22
 * against `~/Documents/projects/qleex-web/src/features/auth/{Master,Admin,Support}AuthPage.tsx`):
 *   - Client  → "Qleex"                       (violet→gold gradient, default)
 *   - Master  → "Qleex" + gold "Master" pill  (mirrors web's gold pill at auth)
 *   - Admin   → "Qleex" + "АДМИНИСТРИРОВАНИЕ" (uppercase tracked subtitle)
 *   - Support → "Qleex Support" + "Панель поддержки"
 *   - Staff   → "Qleex" + i18n subtitle       (universal — used by OTP send for
 *                                              admin+support+finance because
 *                                              OtpEmailService doesn't know
 *                                              which staff sub-site at send time)
 *
 * Why one file: variants share enough markup that splitting would duplicate
 * Outlook-fallback gymnastics. Each component returns a single ReactNode meant
 * to slot directly into LayoutV2's `wordmark` prop.
 *
 * Outlook compatibility: the gold "Master" badge uses `background-image` for
 * the gradient + `background-color: #D4AF37` solid fallback. Word renderer
 * strips background-image, sees the solid gold — still readable and on-brand.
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
  // 2026-05-22 v3: mirrors MasterAuthPage.tsx:349-356 (post-redesign):
  //   <span class="font-display block text-[30px] font-bold text-white">Qleex</span>
  //   <div class="mt-2">
  //     <span class="font-display rounded-md px-2.5 py-0.5 text-[12px]
  //                   font-semibold uppercase tracking-[0.18em]"
  //           style="background: linear-gradient(135deg, gold 0%, #F0D78C 100%);
  //                  color: #1A1625">Master</span>
  //   </div>
  // Gold "Master" pill UNDER the wordmark (parallels Admin's black pill
  // pattern — consistent layout across staff sub-sites). Pill font is
  // Lora serif to match the wordmark elegance. Outlook MSO sees solid
  // #D4AF37 gold fallback (background-image stripped, color attribute
  // honored).
  const wordmarkWhiteStyle = {
    ...typographyV2.wordmark,
    color: '#FFFFFF',
    margin: 0,
    display: 'block' as const,
  };
  const pillContainerStyle = {
    margin: '10px 0 0 0',
    textAlign: 'center' as const,
  };
  const badgeStyle = {
    display: 'inline-block' as const,
    backgroundColor: colorsV2.gradientEnd, // #D4AF37 — Outlook solid gold fallback
    backgroundImage: `linear-gradient(135deg, ${colorsV2.gradientEnd} 0%, #F0D78C 100%)`,
    color: '#1A1625',
    // 2026-05-22 (revert per user): keep Inter sans-serif for the Master
    // pill (the original auth-page style — Lora felt too dressed-up for
    // the gold treatment). Admin pill stays Lora; Master stays Inter.
    fontFamily: "'Inter', -apple-system, BlinkMacSystemFont, 'Helvetica Neue', Helvetica, Arial, sans-serif",
    fontSize: '11px',
    fontWeight: 700,
    textTransform: 'uppercase' as const,
    letterSpacing: '0.05em',
    padding: '2px 8px',
    borderRadius: '6px',
    lineHeight: '14px',
  };
  return (
    <>
      <span style={wordmarkWhiteStyle}>Qleex</span>
      <div style={pillContainerStyle}>
        <span style={badgeStyle}>Master</span>
      </div>
    </>
  );
}

export function WordmarkAdmin(): ReactNode {
  // Mirrors AdminAuthPage.tsx:140-146 (post 2026-05-22 redesign):
  //   <h1 class="font-display text-[32px] font-bold ... text-foreground">Qleex</h1>
  //   <div class="mt-2">
  //     <span class="rounded-md bg-foreground px-2 py-0.5 text-[11px] font-bold
  //                   uppercase tracking-wider text-background">Admin</span>
  //   </div>
  // Black "Admin" pill UNDER the wordmark (not inline like Master's gold pill).
  // Pill text "Admin" is locale-stable (Latin) — matches the Master pill pattern.
  // 2026-05-22 v3: class hooks added (`qleex-admin-wordmark` /
  // `qleex-admin-pill`) so the dark-mode @media block in LayoutAdminV2 can
  // invert colors. In light mode: dark wordmark, dark pill bg + white pill
  // text (matches admin auth-page). In dark mode: white wordmark, white
  // pill bg + dark pill text — keeps the contrast inverted but readable.
  const adminWordmarkStyle = {
    ...typographyV2.wordmark,
    fontWeight: 700,
    color: '#1A1625', // light-mode default; .qleex-admin-wordmark CSS flips in dark
    margin: 0,
    display: 'inline-block' as const,
  };
  const adminPillContainerStyle = {
    margin: '10px 0 0 0',
    textAlign: 'center' as const,
  };
  const adminPillStyle = {
    display: 'inline-block' as const,
    backgroundColor: '#1A1625', // light-mode default; flipped in dark via class
    color: '#FAFAF8',
    fontFamily: typographyV2.wordmark.fontFamily,
    fontSize: '12px',
    fontWeight: 600,
    textTransform: 'uppercase' as const,
    letterSpacing: '0.18em',
    padding: '2px 10px',
    borderRadius: '6px',
    lineHeight: '16px',
  };
  return (
    <>
      <div className="qleex-admin-wordmark" style={adminWordmarkStyle}>Qleex</div>
      <div style={adminPillContainerStyle}>
        <span className="qleex-admin-pill" style={adminPillStyle}>Admin</span>
      </div>
    </>
  );
}

export function WordmarkSupport(): ReactNode {
  // 2026-05-22 v2: matches SupportAuthPage.tsx post-redesign — "Qleex"
  // wordmark + violet "Support" pill UNDER it (parallels Master gold
  // and Admin black pill pattern). HeadphonesIcon dropped per user.
  //
  // Auth source:
  //   <h1 class="font-display text-[32px] font-bold ...">Qleex</h1>
  //   <span class="rounded-md bg-primary px-2 py-0.5 text-[11px] font-bold
  //                uppercase tracking-wider text-white">Support</span>
  //   <p class="mt-2 text-[13px] text-text-muted">Панель поддержки</p>
  const wordmarkStyle = {
    ...typographyV2.wordmark,
    fontWeight: 700,
    color: '#1A1625',
    margin: 0,
    display: 'inline-block' as const,
  };
  const pillContainerStyle = {
    margin: '10px 0 0 0',
    textAlign: 'center' as const,
  };
  // 2026-05-22 v3: mirrors SupportAuthPage.tsx exactly —
  //   font-mono text-[11px] font-semibold tracking-[0.12em]
  //   bg-primary text-white rounded-md px-2.5 py-0.5
  // Mono is the third distinct font in the staff trio
  // (Master=Inter, Admin=Lora, Support=Mono).
  const pillStyle = {
    display: 'inline-block' as const,
    backgroundColor: colorsV2.gradientStart, // #7C3AED brand violet
    color: '#FFFFFF',
    fontFamily: "'Geist Mono', ui-monospace, SFMono-Regular, Menlo, Consolas, 'Liberation Mono', monospace",
    fontSize: '11px',
    fontWeight: 600,
    textTransform: 'uppercase' as const,
    letterSpacing: '0.12em',
    padding: '2px 10px',
    borderRadius: '6px',
    lineHeight: '16px',
  };
  const supportSubtitleStyle = {
    ...subtitleStyle,
    fontSize: '13px',
    color: '#6E6188',
    margin: '12px 0 0 0',
  };
  // Class hooks so the `.qleex-support` dark-mode @media block in
  // LayoutSupportV2 can flip the wordmark + subtitle to light colors on
  // the neutral dark card. Without these the inline dark text disappears
  // on dark bg (user feedback 2026-05-22).
  return (
    <>
      <div className="qleex-support-wordmark" style={wordmarkStyle}>Qleex</div>
      <div style={pillContainerStyle}>
        <span style={pillStyle}>Support</span>
      </div>
      <div className="qleex-support-subtitle" style={supportSubtitleStyle}>{'[[#{support.layout.subtitle}]]'}</div>
    </>
  );
}
