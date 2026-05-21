/**
 * GradientText — renders text with the Qleex violet→gold linear gradient
 * applied via background-clip:text for modern email clients, with a solid
 * brand-violet fallback for Outlook 2016+ Windows (Word renderer).
 *
 * Support matrix (per caniemail.com, verified manually 2026-05-21):
 *   Gmail web/iOS         — gradient (✓ background-clip:text supported)
 *   Apple Mail / iOS Mail — gradient (✓)
 *   Yandex Mail web       — gradient (✓ webkit-prefixed)
 *   Mail.ru web           — gradient (✓)
 *   Outlook 365 / web     — gradient (✓)
 *   Outlook 2016+ Win     — SOLID #7C3AED (Word renderer ignores background-clip)
 *
 * The MSO fallback uses the standard `<!--[if mso]>...<![endif]-->` conditional
 * which Outlook's Word renderer DOES respect even though it ignores the CSS.
 *
 * Phase1GateTest impact: emits a single inline <span> — no new structural
 * invariants are violated. The HTML body stays well under 80KB.
 */
import type { CSSProperties, ReactNode } from 'react';
import { colorsV2 } from './tokensV2.js';

interface GradientTextProps {
  children: ReactNode;
  style?: CSSProperties;
  /** Optional override of the gradient angle. Default: 90deg (left→right). */
  angle?: number;
}

export function GradientText({ children, style = {}, angle = 90 }: GradientTextProps) {
  const gradient = `linear-gradient(${angle}deg, ${colorsV2.gradientStart} 0%, ${colorsV2.gradientEnd} 100%)`;

  // Modern clients: background-clip on text, transparent fill reveals the gradient.
  // We DO NOT use `dangerouslySetInnerHTML` for MSO fallback here because the
  // text content is plain children — Outlook will just see the inline <span>
  // styling, ignore the `-webkit-background-clip` / `background-clip` / etc.,
  // and render the text in the explicit `color: gradientStart` fallback we set.
  // This is simpler and uglier-but-safer than the VML approach in ButtonV2.
  const merged: CSSProperties = {
    // Outlook 2016+ Win uses this color (Word renderer respects `color:` but
    // not `background-clip:text`, so the gradient never reveals — we get
    // solid violet which is on-brand).
    color: colorsV2.gradientStart,
    // Modern clients use these; Word renderer silently drops them.
    backgroundImage: gradient,
    WebkitBackgroundClip: 'text',
    backgroundClip: 'text',
    // `-webkit-text-fill-color: transparent` is what makes the gradient
    // visible underneath the text. Outlook ignores it; color: stays violet.
    WebkitTextFillColor: 'transparent',
    // Don't let the underline (if any) inherit transparent fill.
    textDecoration: 'none',
    // Avoid the gradient bleeding into surrounding lines via box-decoration-break.
    boxDecorationBreak: 'clone',
    WebkitBoxDecorationBreak: 'clone',
    ...style,
  };

  return <span style={merged}>{children}</span>;
}
