#!/usr/bin/env node
/**
 * Compile MJML sources → email-safe HTML with inline CSS.
 *
 *   src/main/resources/email-src/<name>.mjml
 *     ↓ mjml() — compile to a single HTML string with table-based layout
 *     ↓ juice() — inline every <style> rule into element style="" attributes (Gmail strips
 *                 <style>; tested 2026)
 *     ↓ html-validate — fail on missing alt, broken markup, etc.
 *   src/main/resources/templates/email/<name>.html
 *
 * Files starting with `_` (e.g. `_layout.mjml`, `_partials/header.mjml`) are partials —
 * they are <mj-include>'d by the top-level templates and never compiled standalone.
 *
 * Driven by Gradle (`./gradlew compileEmailTemplates`); the npm script is for ad-hoc dev.
 */
const fs = require('fs');
const path = require('path');
const mjml2html = require('mjml');
const juice = require('juice');
const { HtmlValidate, formatterFactory } = require('html-validate');

const REPO_ROOT = path.resolve(__dirname, '..');
const SRC_DIR = path.join(REPO_ROOT, 'src/main/resources/email-src');
const OUT_DIR = path.join(REPO_ROOT, 'src/main/resources/templates/email');

function listTopLevelMjml(dir) {
  if (!fs.existsSync(dir)) return [];
  return fs
    .readdirSync(dir, { withFileTypes: true })
    .filter((e) => e.isFile() && e.name.endsWith('.mjml') && !e.name.startsWith('_'))
    .map((e) => path.join(dir, e.name));
}

function compileOne(srcPath) {
  const raw = fs.readFileSync(srcPath, 'utf8');
  const result = mjml2html(raw, {
    filePath: srcPath,
    keepComments: false,
    minify: false, // juice handles inlining; minification later if size becomes an issue
    // 'soft' tolerates Thymeleaf-flavoured attributes (th:if, th:each, th:href, …) that the
    // strict MJML schema would reject. Real MJML structural errors still fail the build because
    // the compiler returns no html string in that case (we check below).
    validationLevel: 'soft',
  });
  if (!result.html) {
    const formatted = (result.errors ?? [])
      .map((e) => `  ${e.tagName ?? '?'}@${e.line ?? '?'}: ${e.message}`)
      .join('\n');
    throw new Error(`MJML compile error in ${path.basename(srcPath)}:\n${formatted || '(no html emitted)'}`);
  }
  // PR-17 — restore Thymeleaf URL substitution on CTA buttons.
  // Background: <mj-button th:href="..."> compiles to a styled <p> with NO
  // <a> wrapper because MJML doesn't recognise th:href as the trigger for
  // anchor generation. Result: every CTA across all 25 email templates
  // rendered as non-clickable text in production. Verified pre-fix on
  // booking-confirmed-ru.html (only 4 <a> tags total — all from the
  // legal footer).
  //
  // Fix: MJML templates now use the literal placeholder href:
  //   <mj-button href="THYMELEAF:ctaUrl" align="left">[[${ctaLabel}]]</mj-button>
  // MJML happily generates <a href="THYMELEAF:ctaUrl"> (anchor created
  // because href is non-empty). Post-process here swaps that placeholder
  // for a parallel Thymeleaf attribute that the runtime renderer
  // evaluates and overrides the placeholder href:
  //   href="THYMELEAF:ctaUrl"  →  href="#" th:href="${ctaUrl}"
  // Variable name is the part after the colon, supporting all the URL
  // model vars in use: ctaUrl, downloadUrl, fiscalReceiptUrl, loginUrl.
  //
  // Why both attributes: html-validate refuses target="_blank" without an
  // href present (correctly — anchors with target but no href are
  // navigation traps in some assistive tech). The `#` placeholder
  // satisfies the static validator; Thymeleaf's th:href takes precedence
  // at render time and rewrites the attribute to the real URL. Recipients
  // never see the `#` because the email body they receive is post-
  // Thymeleaf-render.
  const withThHref = result.html.replace(
    // PR-17 review-fix MED-1: include `_` so snake_case model vars also
    // match. None today, but a future template adding href="THYMELEAF:cta_url"
    // would silently no-op without this — and the resulting non-clickable
    // CTA would only surface at test time (or worse, on a user complaint).
    /href="THYMELEAF:([A-Za-z][A-Za-z0-9_]*)"/g,
    (_, varName) => `href="#" th:href="\${${varName}}"`,
  );
  // PR-17 review-fix MED-1 + MED-3: fail the build if any THYMELEAF:
  // marker survives the post-process. Catches regex no-ops from a future
  // change to MJML's HTML serialiser (e.g. single-quoted attributes), an
  // unsupported variable-name shape, or a developer who copy-pasted the
  // marker without checking that the regex matches. Loud build failure
  // is strictly better than a silent CTA regression that the runtime
  // test would only catch for templates with fixtures.
  if (withThHref.includes('href="THYMELEAF:') || withThHref.includes("href='THYMELEAF:")) {
    throw new Error(
      `Post-process failed in ${path.basename(srcPath)}: 'THYMELEAF:' placeholder survived. ` +
        `Likely cause: variable name shape not matched by /THYMELEAF:([A-Za-z][A-Za-z0-9_]*)/, ` +
        `or MJML emitted single-quoted attributes (extend the regex), or the marker was copy-` +
        `pasted into a context the post-process doesn't visit.`,
    );
  }
  // Inline <style> blocks. Gmail and many other clients strip <head> styles —
  // juice rewrites every selector into an inline style="" attribute. Preserves
  // @media (prefers-color-scheme) blocks (no element matches), so dark-mode
  // overrides survive.
  const inlined = juice(withThHref, {
    preserveMediaQueries: true,
    preserveFontFaces: true,
    preserveImportant: true,
    inlinePseudoElements: false,
  });
  return inlined;
}

async function validateMarkup(html, name, htmlValidate) {
  const report = await htmlValidate.validateString(html);
  if (!report.valid) {
    const formatter = formatterFactory('stylish');
    process.stderr.write(`html-validate ${name}:\n${formatter(report.results)}\n`);
    return false;
  }
  return true;
}

// PR-22 plan §13.4 — Gmail clips messages whose body exceeds ~102 KB into a
// "[Message clipped] View entire message" link. The legal footer
// (List-Unsubscribe, юрлицо details, privacy/terms links) lives at the BOTTOM
// of every template, so a clipped message ALSO drops the unsubscribe link
// — a Gmail bulk-sender violation under the Feb 2024 / Nov 2025 requirements.
// Catch the regression at build time before it ships.
//
// PR-22 review-fix HIGH-1: this build check measures only the rendered HTML
// body — NOT the full RFC 5322 wire message. The on-the-wire message
// (multipart/alternative wrapper + 8 compliance headers + plain-text part
// + base64-encoded attachments via PR-19) is materially larger than this
// number. The build cap is now positioned as an EARLY-WARNING signal at
// 80 KB; the authoritative enforcement lives in PostboxRawMessageBuilder
// where the actual wire bytes are known and the 102 KB Gmail limit + the
// 10 MB Postbox limit can both be checked accurately.
//
// 80 KB cap absorbs:
//  - ~2 KB compliance headers + Message-ID + From/To/Subject
//  - 0.5-2 KB plain-text companion
//  - ~67 KB of additional headroom for an embedded image, RRULE-heavy
//    .ics attachment, or multipart wrapping overhead — anything over
//    80 KB HTML body is a strong signal worth investigating before
//    the wire-side check fires.
const GMAIL_BUILD_WARN_BYTES = 80 * 1024;

function checkSize(html, name) {
  // Bytes, not chars — UTF-8 expansion of Cyrillic doubles the byte count
  // vs the String length and Gmail measures bytes.
  const bytes = Buffer.byteLength(html, 'utf8');
  if (bytes > GMAIL_BUILD_WARN_BYTES) {
    process.stderr.write(
      `size cap ${name}: ${bytes} bytes > ${GMAIL_BUILD_WARN_BYTES} bytes (early-warning ` +
        `threshold; Gmail clips full wire message at ~102 KB and the runtime check in ` +
        `PostboxRawMessageBuilder enforces that). At 80 KB HTML body the wire message is ` +
        `already approaching the Gmail clip threshold once headers + plain-text part + ` +
        `attachments are added. Common causes: a base64-inlined image in <mj-image src="data:..."> ` +
        `(move to a CDN-hosted URL), a marketing template with very long Cyrillic copy ` +
        `(consider a "view in browser" link). Clipped messages hide the legal footer + ` +
        `List-Unsubscribe link — RFC 8058 + Gmail bulk-sender violation.\n`,
    );
    return false;
  }
  return true;
}

// PR-22 plan §13.4 — every compiled HTML template MUST have a sibling .txt
// file under templates/email/. The plain-text part is delivered alongside
// HTML via multipart/alternative; mail clients without HTML rendering
// (text-only readers, some accessibility tools, some legacy desktop clients)
// fall back to the .txt body. A missing .txt produces a blank message body
// for those users — a silent UX regression not caught by html-validate.
function checkPlainTextCompanion(name) {
  const base = name.replace(/\.html$/, '');
  const txtPath = path.join(OUT_DIR, `${base}.txt`);
  if (!fs.existsSync(txtPath)) {
    // PR-22 review-fix LOW-3: use txtPath directly so the message stays
    // accurate if OUT_DIR ever moves (e.g. a multi-module refactor).
    process.stderr.write(
      `missing companion ${name}: expected ${txtPath} to exist. Every compiled template needs a ` +
        `hand-written plain-text body for the multipart/alternative fallback (text-only mail ` +
        `clients fall back to this body). Add ${txtPath} and re-run.\n`,
    );
    return false;
  }
  return true;
}

async function main() {
  fs.mkdirSync(OUT_DIR, { recursive: true });

  // The Thymeleaf templates use `<th:block th:fragment="…">` and `[(${var})]` constructs
  // that html-validate flags as "unknown attribute" / "non-standard text". We disable
  // those rules for email output where the inputs are deliberately Thymeleaf-aware.
  const htmlValidate = new HtmlValidate({
    extends: ['html-validate:document', 'html-validate:standard'],
    rules: {
      // Email needs explicit width/height on tables for Outlook; html-validate flags this.
      'no-deprecated-attr': 'off',
      // MJML emits <table role="presentation" ...> with `role="presentation"` even on
      // non-table parents in some cases; allow.
      'no-redundant-role': 'off',
      // Thymeleaf attribute syntax (`th:fragment`, `th:replace`) is unknown to the validator.
      'attribute-allowed-values': 'off',
      'no-unknown-elements': 'off',
      // `style` attributes are mandatory for email — don't flag them.
      'no-inline-style': 'off',
    },
  });

  const sources = listTopLevelMjml(SRC_DIR);
  if (sources.length === 0) {
    process.stderr.write(`No MJML sources found in ${SRC_DIR}\n`);
    process.exit(0); // not an error — task may run before templates exist (early dev)
  }

  let okCount = 0;
  let failCount = 0;
  for (const src of sources) {
    const name = path.basename(src).replace(/\.mjml$/, '.html');
    const outPath = path.join(OUT_DIR, name);
    try {
      const html = compileOne(src);
      // Run all gates BEFORE writing the .html. PR-22 review-fix BLOCKER-1:
      // writing the .html and THEN failing on missing .txt left an orphan
      // partial-state .html in the source tree — a `git commit -a` between
      // run-1 (write+fail) and run-2 (companion-add+pass) would land a
      // template-without-companion in source control. Pre-write check
      // means the .html is only written when ALL gates pass.
      const checks = [
        await validateMarkup(html, name, htmlValidate),
        checkSize(html, name),
        checkPlainTextCompanion(name),
      ];
      if (!checks.every(Boolean)) {
        failCount++;
        continue;
      }
      fs.writeFileSync(outPath, html, 'utf8');
      process.stdout.write(`  ✓ ${name}\n`);
      okCount++;
    } catch (e) {
      process.stderr.write(`  ✗ ${name}: ${e.message}\n`);
      failCount++;
    }
  }

  process.stdout.write(`\nMJML compile: ${okCount} ok, ${failCount} failed\n`);
  if (failCount > 0) process.exit(1);
}

main().catch((e) => {
  process.stderr.write(`fatal: ${e.stack ?? e.message}\n`);
  process.exit(1);
});
