/**
 * Type-safe brand-image wrapper (ADR 0012 Phase 2.2 + § Image strategy).
 *
 * Two purposes:
 *
 *   1. **Compile-time alt-text enforcement** — `alt` is a required prop.
 *      Accessibility regression caught at build time, not in the
 *      ReactEmailPhase1GateTest assertion. WCAG-AA + 181-ФЗ compliant.
 *
 *   2. **CID/hosted dispatch ready** — `kind` prop allows future Phase 2b
 *      CID-attachment wiring (per ADR § CID wiring prerequisite). Today
 *      `kind="hosted"` is the only supported value; `cid` + `cid-with-fallback`
 *      are reserved for when EmailAttachment gains `contentId: String?`
 *      and PostboxRawMessageBuilder switches multipart/mixed →
 *      multipart/related on CID-bearing parts.
 *
 * For hosted images the `src` MUST start with `https://qleex.com/` —
 * ReactEmailPhase1GateTest asserts this; other origins are stripped by
 * many mail clients' image proxies and the brand pixel won't render.
 * Phase 2b may introduce `static.qleex.com` as a DKIM-aligned subdomain
 * per ADR Image Strategy Option B.
 */
import { Img as RxImg } from '@react-email/components';
import type { ReactNode } from 'react';

interface ImgProps {
  /** Required for accessibility — never optional. WCAG-AA. */
  alt: string;
  /** Required for Outlook (prevents layout shift before image loads). */
  width: number;
  height: number;
  /** `cid` + `cid-with-fallback` reserved for Phase 2b. */
  kind: 'hosted' | 'cid' | 'cid-with-fallback';
  /** For kind='hosted' OR 'cid-with-fallback': the qleex.com URL. */
  src?: string;
  /** For kind='cid' OR 'cid-with-fallback': the Content-ID without angle brackets. */
  contentId?: string;
  /** Optional inline style override. */
  style?: Record<string, string | number>;
  /** Optional className for dark-mode hooks. */
  className?: string;
}

function ensureAltNonEmpty(alt: string): void {
  if (!alt || alt.trim().length === 0) {
    throw new Error(
      'Img: `alt` must be non-empty. Accessibility regression — every email image must ' +
        'have a meaningful alt for screen readers AND for users who block images by default ' +
        '(Yandex Mail, Mail.ru, Outlook default to images blocked for new senders).',
    );
  }
}

export function Img(props: ImgProps): ReactNode {
  ensureAltNonEmpty(props.alt);

  switch (props.kind) {
    case 'hosted': {
      if (!props.src) {
        throw new Error('Img kind=hosted requires `src`.');
      }
      return (
        <RxImg
          src={props.src}
          alt={props.alt}
          width={props.width}
          height={props.height}
          style={props.style ?? { display: 'block' }}
          className={props.className}
        />
      );
    }
    case 'cid':
    case 'cid-with-fallback': {
      // Phase 2b: when CID wiring lands in EmailAttachment +
      // PostboxRawMessageBuilder, this branch emits
      //   <img src="cid:${contentId}"> for kind=cid
      // OR a <picture>/<img> pair for kind=cid-with-fallback that races
      // the CID part against the hosted URL.
      throw new Error(
        `Img kind="${props.kind}" not yet supported. Phase 2b wires CID attachment ` +
          'through EmailAttachment + PostboxRawMessageBuilder (see ADR 0012 § CID wiring ' +
          'prerequisite). Use kind="hosted" for now.',
      );
    }
  }
}
