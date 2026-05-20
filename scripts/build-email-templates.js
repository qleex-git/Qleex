#!/usr/bin/env node
/**
 * Compile MJML + react-email sources → email-safe HTML with inline CSS.
 *
 * Two branches gated by file extension (ADR 0012 — parallel pipelines through
 * Phase 3, MJML retired in Phase 4):
 *
 *   src/main/resources/email-src/<name>.mjml
 *     ↓ mjml() — compile to a single HTML string with table-based layout
 *     ↓ post-process THYMELEAF:href → th:href="${var}"
 *     ↓ juice() — inline every <style> rule into element style="" attributes (Gmail strips
 *                 <style>; tested 2026)
 *     ↓ html-validate — fail on missing alt, broken markup, etc.
 *     ↓ size cap + .txt sibling check
 *   src/main/resources/templates/email/<name>.html
 *
 *   src/main/resources/email-src-rx/<name>.tsx
 *     ↓ react-email render() — server-side React render to HTML string
 *     ↓ post-process Thymeleaf-bridge sentinels (6 positions, see
 *       @qleex/email-components/bridge — extracted in Phase 5, was _lib/thymeleaf-bridge.tsx)
 *     ↓ juice() — same inline-CSS step (react-email's pretty:false output keeps some
 *                  <style> blocks for @media; juice harmonises with the MJML branch)
 *     ↓ html-validate — same gate
 *     ↓ size cap + .txt sibling check (txt always at templates/email/<name>.txt — engine-
 *                                       independent, never regenerated)
 *   src/main/resources/templates/email-rx/<name>.html
 *
 * Files starting with `_` (e.g. `_layout.mjml`, `_partials/header.mjml`) are partials —
 * included from top-level templates and never compiled standalone. Phase 5 — react-email
 * components + bridge + tokens live in `@qleex/email-components` (node_modules), so the
 * `email-src-rx/` directory contains only top-level template files; the previous
 * `email-src-rx/_components/` and `email-src-rx/_lib/` are removed.
 *
 * If `email-src-rx/` doesn't exist, the .tsx branch silently no-ops (current Phase 0
 * state). When Phase 1+ ships react-email TSX sources, both branches run; the engine
 * flag chooses which output Spring reads at send time.
 *
 * Driven by Gradle (`./gradlew compileEmailTemplates`); the npm script is for ad-hoc dev.
 */
const fs = require('fs');
const path = require('path');
const { HtmlValidate, formatterFactory } = require('html-validate');

// MJML + juice are LAZY-required inside compileOne (the .mjml branch).
// Pre-Phase-4 the requires fire every build; post-Phase-4 the .mjml branch
// never runs and the packages can be removed from package.json without
// crashing the script's module-load. The retire script
// (deploy/scripts/phase4-mjml-retire.sh) drops both packages in step D
// and runs ./gradlew compileEmailTemplates in step F to verify — eager
// top-level requires would MODULE_NOT_FOUND at that step and abort the
// retire mid-procedure.
let mjml2html; // initialised on first .mjml compile
let juice;     // initialised on first .mjml compile
function loadMjmlDeps() {
    if (!mjml2html) mjml2html = require('mjml');
    if (!juice) juice = require('juice');
}

const REPO_ROOT = path.resolve(__dirname, '..');
const SRC_DIR = path.join(REPO_ROOT, 'src/main/resources/email-src');
const OUT_DIR = path.join(REPO_ROOT, 'src/main/resources/templates/email');
const SRC_DIR_RX = path.join(REPO_ROOT, 'src/main/resources/email-src-rx');
const OUT_DIR_RX = path.join(REPO_ROOT, 'src/main/resources/templates/email-rx');

function listTopLevelMjml(dir) {
  if (!fs.existsSync(dir)) return [];
  return fs
    .readdirSync(dir, { withFileTypes: true })
    .filter((e) => e.isFile() && e.name.endsWith('.mjml') && !e.name.startsWith('_'))
    .map((e) => path.join(dir, e.name));
}

function listTopLevelTsx(dir) {
  if (!fs.existsSync(dir)) return [];
  return fs
    .readdirSync(dir, { withFileTypes: true })
    .filter((e) => e.isFile() && e.name.endsWith('.tsx') && !e.name.startsWith('_'))
    .map((e) => path.join(dir, e.name));
}

function compileOne(srcPath) {
  loadMjmlDeps();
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

/**
 * Render a react-email .tsx source to HTML by spawning a `tsx`-launched helper
 * process. The helper dynamic-imports the .tsx component, invokes
 * `@react-email/render`, and writes the resulting HTML to stdout. The helper
 * runs in a separate process so the build script doesn't need to register a
 * TS loader in its own runtime (CommonJS, no top-level await).
 *
 * Costs: ~200-500 ms per template (tsx startup + module load). For 34
 * templates that's ~10-15 s — acceptable for a build-time step.
 */
function compileOneTsx(srcPath) {
  const { execFileSync } = require('node:child_process');
  // execFileSync on Windows does not auto-resolve .cmd/.bat shims for npm
  // bin scripts — node_modules/.bin/tsx is a POSIX shell wrapper that
  // Windows can't execute directly; the matching .cmd wrapper must be
  // invoked explicitly. existsSync on the POSIX file succeeded then
  // spawn failed with ENOENT — silent on Linux/macOS, breaks on Windows.
  const tsxBinName = process.platform === 'win32' ? 'tsx.cmd' : 'tsx';
  const tsxBin = path.join(REPO_ROOT, 'node_modules/.bin', tsxBinName);
  if (!fs.existsSync(tsxBin)) {
    throw new Error(
      `tsx not installed at ${tsxBin}. Run \`./gradlew npmInstall\` or \`npm install\` ` +
        `to bring in the react-email + tsx dependencies.`,
    );
  }
  const helperPath = path.join(REPO_ROOT, 'scripts/render-tsx-template.ts');
  if (!fs.existsSync(helperPath)) {
    throw new Error(`render-tsx-template.ts helper missing at ${helperPath}.`);
  }
  let rawHtml;
  try {
    // Pass --tsconfig as a CLI flag (tsx 4.19+) instead of TSX_TSCONFIG_PATH
    // env var: on Windows the env var doesn't propagate through the .cmd
    // shim wrapper to the underlying node process — tsx fell back to
    // esbuild's `jsx: 'transform'` default which emits React.createElement
    // calls without a React import → `React is not defined` at render time.
    // The CLI flag is read directly by tsx's option parser and survives the
    // shim crossing.
    rawHtml = execFileSync(
      tsxBin,
      ['--tsconfig', 'tsconfig.email.json', helperPath, srcPath],
      {
        encoding: 'utf8',
        cwd: REPO_ROOT,
        stdio: ['ignore', 'pipe', 'inherit'],
        maxBuffer: 16 * 1024 * 1024,
        // Windows: Node refuses to execFile a .cmd directly (EINVAL) — .cmd
        // must go through cmd.exe shell. POSIX is unaffected but enabling
        // shell here is harmless. CVE-2024-27980 noted: `shell: true` is
        // safe when argv is an array (no shell interpolation of args) and
        // when the executable path is trusted (we built it ourselves from
        // path.join + repo root). Both invariants hold here.
        shell: process.platform === 'win32',
      },
    );
  } catch (e) {
    throw new Error(
      `react-email render failed for ${path.basename(srcPath)}: ${e.message}`,
    );
  }
  // ADR 0012 — Thymeleaf-bridge post-process lives here. Sentinel substitutions
  // for the 6 positions (text/i18n via HTML-comment, attr/style/url/each/conditional
  // via underscore-bracketed) land in Phase 1.2; this pass is currently a no-op
  // so the .tsx branch wires end-to-end without any TSX templates yet.
  const withBridges = applyThymeleafBridge(rawHtml, srcPath);
  // Re-apply the same legacy href substitution the MJML branch uses so a .tsx
  // template emitting `href="THYMELEAF:ctaUrl"` (via the bridge in Phase 1.2)
  // produces the same Thymeleaf attribute pair as MJML output.
  const withThHref = withBridges.replace(
    /href="THYMELEAF:([A-Za-z][A-Za-z0-9_]*)"/g,
    (_, varName) => `href="#" th:href="\${${varName}}"`,
  );
  if (withThHref.includes('href="THYMELEAF:') || withThHref.includes("href='THYMELEAF:")) {
    throw new Error(
      `Post-process failed in ${path.basename(srcPath)}: 'THYMELEAF:' placeholder survived ` +
        `the regex replace. Same fix as the MJML branch — see scripts/build-email-templates.js`,
    );
  }
  // ADR 0012 §1.1.bis decision: react-email's render emits inline `style="..."`
  // attributes directly on every styled element + keeps our dark-mode @media
  // block intact in <style>. Running juice on the result fails (juice's
  // CSS parser chokes on react-emitted camelCase attribute names like
  // `cellPadding` / `charSet` — empirical failure caught Phase 1.4a smoke).
  // Juice would also be a no-op for the inline-style elements and a wrong
  // op for the @media rules (we DO want them in <style>, not inlined).
  // So the .tsx branch skips juice entirely; the @media + inline-style mix
  // matches what mail clients expect.
  return withThHref;
}

/**
 * Thymeleaf-bridge post-process. Converts the `data-th-*` aliases emitted by
 * the bridge components (Show / Hide / Each in
 * `@qleex/email-components/bridge`, the shared package Phase 5 extracted
 * from this repo's former `email-src-rx/_lib/thymeleaf-bridge.tsx`) into
 * native Thymeleaf attributes. ADR 0012 Phase 1.2.
 *
 * Why we need this layer: React 18's renderToStaticMarkup strips
 * colon-prefixed attribute names (`th:if`, `th:each`, …) in development.
 * `data-*` attributes always pass through. The bridge emits the `data-*`
 * form; this post-process renames to the Thymeleaf form the runtime expects.
 *
 * Substitutions performed (in order):
 *   1.  `<th-block data-th-if="EXPR">…</th-block>`
 *       → `<th:block th:if="${EXPR}">…</th:block>`
 *   2.  `<th-block data-th-unless="EXPR">…</th-block>`
 *       → `<th:block th:unless="${EXPR}">…</th:block>`
 *   3.  `<th-block data-th-each="AS:ITEMS">…</th-block>`
 *       → `<th:block th:each="AS : ${ITEMS}">…</th:block>`
 *   4.  `</th-block>` → `</th:block>` (catches any closing tag the
 *       open-tag patterns missed because of unrelated trailing attrs)
 *
 * Text-position constructs (Var / I18n) emit Thymeleaf inline syntax
 * directly (`[[${var}]]`, `[[#{key}]]`) — no post-process needed.
 *
 * Href bridge (TH.attr) emits `href="THYMELEAF:varName"` — handled by the
 * existing legacy regex in compileOneTsx (and the MJML branch's compileOne).
 *
 * Failure modes:
 *  - Sentinel residue after substitution (`__TH_…` or remaining `<th-block`)
 *    indicates either a typo in this file's regexes OR a future component
 *    pattern that doesn't match. Build fails loud.
 */
function applyThymeleafBridge(html, srcPath) {
  // 1. th:if — data-th-if alias.
  let out = html.replace(
    /<th-block\s+data-th-if="([^"]+)"\s*>/g,
    (_, expr) => `<th:block th:if="\${${expr}}">`,
  );
  // 2. th:unless — data-th-unless alias.
  out = out.replace(
    /<th-block\s+data-th-unless="([^"]+)"\s*>/g,
    (_, expr) => `<th:block th:unless="\${${expr}}">`,
  );
  // 3. th:each — data-th-each="as:items" alias.
  out = out.replace(
    /<th-block\s+data-th-each="([^":]+):([^"]+)"\s*>/g,
    (_, asVar, items) => `<th:block th:each="${asVar} : \${${items}}">`,
  );
  // 4. Closing tag.
  out = out.replace(/<\/th-block>/g, '</th:block>');

  // 5. <html data-th-lang="X"> → <html ... th:lang="${X}"> (runtime-locale
  // attribute on the root element; the Layout component emits both static
  // `lang="ru"` AND `data-th-lang="langTag"`, Thymeleaf rewrites `lang` at
  // render time per recipient's `User.preferredLanguage`).
  out = out.replace(
    /<html([^>]*?) data-th-lang="([^"]+)"([^>]*)>/g,
    (_, pre, expr, post) => `<html${pre}${post} th:lang="\${${expr}}">`,
  );

  // Fail-fast leak detection. Any of these substrings surviving means the
  // bridge emitted something the post-process doesn't recognise.
  const leakPatterns = [
    /__TH_[A-Z_]+/, // legacy underscore-bracketed sentinel (rejected design)
    /<!--TH:[a-zA-Z]/, // legacy HTML-comment sentinel (rejected design)
    /<th-block/, // unrecognised data-th-* alias
    /data-th-(if|unless|each|lang)/, // attribute we should have consumed
  ];
  for (const re of leakPatterns) {
    if (re.test(out)) {
      throw new Error(
        `Thymeleaf-bridge post-process leak in ${path.basename(srcPath)}: ` +
          `pattern ${re} survived. Either the bridge emitted an unexpected shape, ` +
          `or this post-process is missing a substitution. Check ` +
          `the @qleex/email-components/bridge package (Phase 5) for new ` +
          `constructs and add the corresponding substitution above.`,
      );
    }
  }
  return out;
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
// file. The plain-text part is delivered alongside HTML via multipart/alternative;
// mail clients without HTML rendering (text-only readers, some accessibility
// tools, some legacy desktop clients) fall back to the .txt body. A missing
// .txt produces a blank message body for those users — a silent UX regression
// not caught by html-validate.
//
// ADR 0012 — txt companions live ONLY at templates/email/<name>.txt (engine-
// independent, hand-written, never generated). The react-email branch checks
// the same canonical location so the runtime renderer can read the same .txt
// regardless of which engine produced the HTML.
function checkPlainTextCompanion(name) {
  const base = name.replace(/\.html$/, '');
  const txtPath = path.join(OUT_DIR, `${base}.txt`);
  if (!fs.existsSync(txtPath)) {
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
      // ADR 0012 — react-email emits an XHTML 1.0 Transitional doctype (legacy
      // email-client compatibility); MJML emits HTML5. Both work in every mail
      // client. The validator's "doctype should be html" preference is
      // academic for email.
      'doctype-html': 'off',
      // ADR 0012 — react-email places the preview <div> directly under <html>
      // (between <head> and <body>) to ensure inbox preview pane reads it
      // BEFORE the body parses. Strictly invalid HTML5 but uniformly accepted
      // by mail clients. MJML hides the preview inside <body>.
      'element-permitted-content': 'off',
    },
  });

  // Branch 1: MJML sources (existing pipeline).
  const mjmlSources = listTopLevelMjml(SRC_DIR);
  let mjmlOk = 0;
  let mjmlFail = 0;
  if (mjmlSources.length === 0) {
    process.stderr.write(`No MJML sources found in ${SRC_DIR}\n`);
  } else {
    for (const src of mjmlSources) {
      const name = path.basename(src).replace(/\.mjml$/, '.html');
      const outPath = path.join(OUT_DIR, name);
      try {
        const html = compileOne(src);
        const checks = [
          await validateMarkup(html, name, htmlValidate),
          checkSize(html, name),
          checkPlainTextCompanion(name),
        ];
        if (!checks.every(Boolean)) {
          mjmlFail++;
          continue;
        }
        fs.writeFileSync(outPath, html, 'utf8');
        process.stdout.write(`  ✓ ${name}\n`);
        mjmlOk++;
      } catch (e) {
        process.stderr.write(`  ✗ ${name}: ${e.message}\n`);
        mjmlFail++;
      }
    }
    process.stdout.write(`\nMJML compile: ${mjmlOk} ok, ${mjmlFail} failed\n`);
  }

  // Branch 2: react-email TSX sources (ADR 0012).
  // No-op when email-src-rx/ doesn't exist OR holds no top-level .tsx — current
  // Phase 0 state. Activates as Phase 1.4+ waves add .tsx files alongside the
  // MJML sources.
  const tsxSources = listTopLevelTsx(SRC_DIR_RX);
  let tsxOk = 0;
  let tsxFail = 0;
  if (tsxSources.length > 0) {
    fs.mkdirSync(OUT_DIR_RX, { recursive: true });
    process.stdout.write(`\nreact-email compile (${tsxSources.length} templates)...\n`);
    for (const src of tsxSources) {
      const name = path.basename(src).replace(/\.tsx$/, '.html');
      const outPath = path.join(OUT_DIR_RX, name);
      try {
        const html = compileOneTsx(src);
        const checks = [
          await validateMarkup(html, name, htmlValidate),
          checkSize(html, name),
          checkPlainTextCompanion(name),
        ];
        if (!checks.every(Boolean)) {
          tsxFail++;
          continue;
        }
        fs.writeFileSync(outPath, html, 'utf8');
        process.stdout.write(`  ✓ ${name}\n`);
        tsxOk++;
      } catch (e) {
        process.stderr.write(`  ✗ ${name}: ${e.message}\n`);
        tsxFail++;
      }
    }
    process.stdout.write(`\nreact-email compile: ${tsxOk} ok, ${tsxFail} failed\n`);
  }

  const totalFail = mjmlFail + tsxFail;
  if (totalFail > 0) process.exit(1);
  if (mjmlOk === 0 && tsxOk === 0) process.exit(0); // early-dev: no templates at all
}

main().catch((e) => {
  process.stderr.write(`fatal: ${e.stack ?? e.message}\n`);
  process.exit(1);
});
