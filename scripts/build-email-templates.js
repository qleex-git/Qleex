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
      const valid = await validateMarkup(html, name, htmlValidate);
      if (!valid) {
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
