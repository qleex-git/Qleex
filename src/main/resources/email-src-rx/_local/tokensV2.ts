/**
 * Extended brand tokens for the v2 email redesign — pilot of ADR 0012 Phase 1.4b.
 *
 * Why a local file (not in @qleex/email-components yet): we want to iterate
 * on visual direction without bumping the shared-package SHA pin in both
 * qleex-git/Qleex AND qleex-git/qleex-web. Once the v2 aesthetic ships
 * and is approved, this file is moved into the shared package and the
 * SHA pin is bumped per docs/runbooks/email-components-upgrade.md.
 *
 * Brand source of truth: qleex-web home page (2026-05-21 screenshots).
 * Key brand moves that the existing tokens were missing:
 *  - violet→gold gradient text as a recurring "brand beat"
 *  - body atmospheric wash (lavender → cream vertical gradient)
 *  - confident spacing (40px card padding, 32px section gap — was 24/0)
 *  - circle motif (icons rendered on rounded backgrounds)
 *  - black-CTA mode for master-facing emails
 */
import { colors } from '@qleex/email-components/tokens';

export const colorsV2 = {
  ...colors,
  // ── atmospheric body bg ────────────────────────────────────────────────
  // 2026-05-22: collapsed the lavender→cream gradient into a single solid
  // lavender tone after preview-walk feedback. Previous gradient faded to
  // near-white (#FAFAF8) past 320px, so the bottom padding-band around the
  // white card read as a "white strip". A single distinctly-lavender tone
  // frames the card on BOTH top and bottom without overlapping the card
  // border (#EAE3F2 hairline — slightly cooler, stays visible).
  bodyGradientTop: '#E5D9F2', // solid lavender frame (RGB 229,217,242)
  bodyGradientBottom: '#E5D9F2', // kept equal — LayoutV2 still references both

  // ── gradient stops for the violet→gold hero phrase ─────────────────────
  gradientStart: '#7C3AED', // brand violet
  gradientEnd: '#D4AF37', // accent gold

  // ── alternate CTA modes ────────────────────────────────────────────────
  ctaBlack: '#000000', // master-side / premium CTAs (qleex.com "Войти как мастер")
  ctaBlackText: '#FFFFFF',

  // ── decorative hairlines ───────────────────────────────────────────────
  hairlineGold: '#D4AF37',
  hairlineViolet: '#7C3AED',
  hairlineFaint: '#EAE3F2',

  // ── v2k motif: code-frame substrate + digits ───────────────────────────
  violetTile: '#F4EFFA',       // lavender substrate inside the gold code-frame
  violetTileDark: '#2A2240',   // dark-mode substrate
  violetCode: '#4B1D74',       // OTP digits color (light)
  violetCodeDark: '#E8DEFF',   // OTP digits color (dark)

  // ── v2k motif: small-caps gold label ───────────────────────────────────
  goldCap: '#B8960C',          // "КОД ВХОДА" small-caps gold (light)
  goldCapDark: '#E0BE5C',      // (dark)

  // ── v2k motif: anti-phishing block ─────────────────────────────────────
  warnBg: '#FBF7EE',           // cream-gold background (light)
  warnBgDark: '#2A1F0F',       // (dark)
  warnTitle: '#7A5A0E',        // bold first line (light)
  warnTitleDark: '#F0D78C',
  warnBody: '#8B6914',         // body line (light)
  warnBodyDark: '#E8C575',

  // ── v2k motif: action links (dark-mode boost) ──────────────────────────
  actionLinkDark: '#C4B5FD',   // "Сменить пароль" links readable on dark card

  // ── destructive / recovery CTA (replaces shared `dangerPink` for v2k) ──
  // Brick #B23A48 — muted warning red. Read as serious without "festive pink".
  // Picked over wine/charcoal/gold-dark/ghost on 2026-05-21 after a 5-variant
  // comparison. Shadow alpha 0.35 matches violet primary, kept consistent.
  dangerBrick: '#B23A48',
} as const;

export const spacingV2 = {
  emailWidth: '600px',
  bodyOuterPadding: '24px', // gutter between body bg and white card
  cardPadding: '40px', // up from 24px in v1 — qleex.com is airy
  cardPaddingTight: '24px',
  heroPaddingTop: '48px',
  heroPaddingBottom: '32px',
  sectionGap: '0', // sections stack flush — visual rhythm via card padding
  ctaPaddingTop: '8px',
  ctaPaddingBottom: '40px',
  footerPaddingTop: '32px',
  footerPaddingBottom: '40px',
  // Pill button geometry
  buttonHeight: 52,
  buttonRadiusPx: 26, // height/2 → true pill
  buttonPadX: 36,
} as const;

export const typographyV2 = {
  // wordmark "Qleex" — matches qleex.com <GradientText>: Lora 600 normal, violet→gold via bg-clip
  wordmark: {
    fontFamily: "'Lora', Georgia, 'Times New Roman', serif",
    fontSize: '32px',
    lineHeight: '40px',
    fontWeight: 600,
    fontStyle: 'normal' as const,
    letterSpacing: '0.005em',
  },
  // hero phrase — Lora bold, dark; one line may be gradient-clipped
  hero: {
    fontFamily: "'Lora', Georgia, 'Times New Roman', serif",
    fontSize: '34px',
    lineHeight: '42px',
    fontWeight: 700,
    letterSpacing: '-0.005em',
  },
  // sub-heading inside body cards (smaller serif)
  serifMedium: {
    fontFamily: "'Lora', Georgia, 'Times New Roman', serif",
    fontSize: '22px',
    lineHeight: '30px',
    fontWeight: 600,
  },
  // body copy — Inter, comfortable reading
  body: {
    fontFamily: "'Inter', -apple-system, BlinkMacSystemFont, 'Helvetica Neue', Helvetica, Arial, sans-serif",
    fontSize: '16px',
    lineHeight: '26px',
    fontWeight: 400,
  },
  // muted text (footnotes, ttl warnings)
  muted: {
    fontFamily: "'Inter', -apple-system, BlinkMacSystemFont, 'Helvetica Neue', Helvetica, Arial, sans-serif",
    fontSize: '13px',
    lineHeight: '20px',
    fontWeight: 400,
  },
  // large display code (OTP, etc.) — confident, tracked
  displayCode: {
    fontFamily: "'Lora', Georgia, 'Times New Roman', serif",
    fontSize: '46px',
    lineHeight: '56px',
    fontWeight: 700,
    letterSpacing: '14px',
  },
} as const;
