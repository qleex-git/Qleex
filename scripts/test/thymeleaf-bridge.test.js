#!/usr/bin/env node
/**
 * Unit + fuzz tests for the Thymeleaf-bridge post-process in
 * scripts/build-email-templates.js. ADR 0012 Phase 1.2.
 *
 * Runs via plain `node` (no test framework, no transpilation). Loud
 * assertion failures with exit code 1; clean exit 0 on success. Invoked
 * from CI before any react-email template touches production.
 */

'use strict';

const { strict: assert } = require('node:assert');

// Mirror the build-script's applyThymeleafBridge by re-implementing it here.
// We could `require` the build script directly but it has side effects on
// import (mjml/juice setup). Keeping the test self-contained costs ~50 lines
// of duplication and dodges the side-effect risk. The duplication is checked
// for drift by an end-to-end build run in CI's "Email build byte-determinism"
// step — if the test and the script disagree, byte-determinism fails.

function applyThymeleafBridge(html) {
  let out = html.replace(
    /<th-block\s+data-th-if="([^"]+)"\s*>/g,
    (_, expr) => `<th:block th:if="\${${expr}}">`,
  );
  out = out.replace(
    /<th-block\s+data-th-unless="([^"]+)"\s*>/g,
    (_, expr) => `<th:block th:unless="\${${expr}}">`,
  );
  out = out.replace(
    /<th-block\s+data-th-each="([^":]+):([^"]+)"\s*>/g,
    (_, asVar, items) => `<th:block th:each="${asVar} : \${${items}}">`,
  );
  out = out.replace(/<\/th-block>/g, '</th:block>');
  return out;
}

function leakCheck(html) {
  const patterns = [/__TH_[A-Z_]+/, /<!--TH:[a-zA-Z]/, /<th-block/, /data-th-(if|unless|each)/];
  return patterns.some((re) => re.test(html));
}

let passed = 0;
let failed = 0;

function test(name, fn) {
  try {
    fn();
    process.stdout.write(`  ✓ ${name}\n`);
    passed++;
  } catch (e) {
    process.stderr.write(`  ✗ ${name}\n    ${e.message}\n`);
    failed++;
  }
}

// --- Position 1: text-node Thymeleaf context variable ---------------------
// Var emits `[[${k}]]` directly; post-process must NOT touch it.

test('Var inline expression passes through untouched', () => {
  const input = '<p>Hello [[${userName}]]!</p>';
  const output = applyThymeleafBridge(input);
  assert.equal(output, input);
  assert.equal(leakCheck(output), false);
});

// --- Position 2: text-node i18n key ---------------------------------------
// I18n emits `[[#{k}]]`; same pass-through.

test('I18n inline expression passes through untouched', () => {
  const input = '<p>[[#{otpLogin.heading}]]</p>';
  const output = applyThymeleafBridge(input);
  assert.equal(output, input);
  assert.equal(leakCheck(output), false);
});

// --- Position 3: href bridge (legacy THYMELEAF: placeholder) --------------
// Handled by the caller's own regex in compileOneTsx, NOT this bridge function.
// The bridge must NOT mangle the href output (it leaves it for the next pass).

test('href THYMELEAF: placeholder passes through this bridge (handled later)', () => {
  const input = '<a href="THYMELEAF:ctaUrl">Click</a>';
  const output = applyThymeleafBridge(input);
  assert.equal(output, input);
});

// --- I18n args emit-shape (forward-compat for RU plurals, Phase 3.3) ------
// Re-implements the I18n() function from thymeleaf-bridge.tsx because that
// file is TSX (build-time TS) and this test runs as plain Node.
//
// DRIFT GUARD (HIGH-2 fix from Phase 2 closeout review): the source TSX
// function MUST emit byte-identical strings for the same inputs. If you
// change `i18nEmit` here OR `I18n` in thymeleaf-bridge.tsx, change BOTH —
// any drift means the test passes while production output changes. The
// existing pipeline's deterministic-build CI gate + ReactEmailPilotSmokeTest
// (which renders pilots through the real TSX bridge) catch divergence
// downstream, but this Node-only test is the fast feedback loop. Phase 3.3
// pre-work: extract this logic to a shared `.cjs` module both TSX and the
// test import — see plan §Phase 3.3 prerequisite.

function i18nEmit(k, args) {
  if (!args || args.length === 0) return `[[#{${k}}]]`;
  const argList = args.map((a) => `\${${a}}`).join(', ');
  return `[[#{${k}(${argList})}]]`;
}

test('I18n with no args emits [[#{key}]]', () => {
  assert.equal(i18nEmit('otpLogin.heading'), '[[#{otpLogin.heading}]]');
});

test('I18n with 1 arg emits parameterised Thymeleaf syntax', () => {
  // Forward-compat for Phase 3.3 reminder plurals — once a property like
  //   email.reminder.body = {0,choice,1#1 час|1<{0,number} часа|4<{0,number} часов}
  // exists in email_ru.properties, Thymeleaf MessageFormat resolves it at render time.
  assert.equal(
    i18nEmit('email.reminder.body', ['hoursUntil']),
    '[[#{email.reminder.body(${hoursUntil})}]]',
  );
});

test('I18n with multiple args emits comma-separated list', () => {
  assert.equal(
    i18nEmit('email.template.message', ['recipientName', 'senderName']),
    '[[#{email.template.message(${recipientName}, ${senderName})}]]',
  );
});

// --- Position 4: Show / th:if ---------------------------------------------

test('Show wraps children in th:block with th:if', () => {
  const input = '<th-block data-th-if="paymentsEnabled"><p>Online</p></th-block>';
  const output = applyThymeleafBridge(input);
  assert.equal(output, '<th:block th:if="${paymentsEnabled}"><p>Online</p></th:block>');
  assert.equal(leakCheck(output), false);
});

test('Show with nested expression value (dotted property)', () => {
  const input = '<th-block data-th-if="user.hasPayments"><span>x</span></th-block>';
  const output = applyThymeleafBridge(input);
  assert.equal(output, '<th:block th:if="${user.hasPayments}"><span>x</span></th:block>');
});

// --- Position 5: Hide / th:unless -----------------------------------------

test('Hide wraps children in th:block with th:unless', () => {
  const input = '<th-block data-th-unless="paymentsEnabled"><p>Offline</p></th-block>';
  const output = applyThymeleafBridge(input);
  assert.equal(output, '<th:block th:unless="${paymentsEnabled}"><p>Offline</p></th:block>');
  assert.equal(leakCheck(output), false);
});

// --- Position 6: Each / th:each -------------------------------------------

test('Each wraps children in th:block with th:each', () => {
  const input = '<th-block data-th-each="b:bookings"><p>x</p></th-block>';
  const output = applyThymeleafBridge(input);
  assert.equal(output, '<th:block th:each="b : ${bookings}"><p>x</p></th:block>');
  assert.equal(leakCheck(output), false);
});

// --- Nested cases ---------------------------------------------------------

test('Nested Show inside Each (different keys)', () => {
  const input =
    '<th-block data-th-each="b:bookings">' +
    '<th-block data-th-if="b.isUpcoming">' +
    '<p>[[${b.serviceName}]]</p>' +
    '</th-block>' +
    '</th-block>';
  const output = applyThymeleafBridge(input);
  const expected =
    '<th:block th:each="b : ${bookings}">' +
    '<th:block th:if="${b.isUpcoming}">' +
    '<p>[[${b.serviceName}]]</p>' +
    '</th:block>' +
    '</th:block>';
  assert.equal(output, expected);
  assert.equal(leakCheck(output), false);
});

test('Nested Show inside Show (same when)', () => {
  const input =
    '<th-block data-th-if="cond"><th-block data-th-if="cond"><i>x</i></th-block></th-block>';
  const output = applyThymeleafBridge(input);
  const expected =
    '<th:block th:if="${cond}"><th:block th:if="${cond}"><i>x</i></th:block></th:block>';
  assert.equal(output, expected);
});

// --- Leak detection: bridge must catch its own bugs -----------------------

test('Leak: unrecognised data-th-* attribute survives → leakCheck reports true', () => {
  const input = '<th-block data-th-switch="x"></th-block>';
  const output = applyThymeleafBridge(input);
  // The post-process leaves `<th-block` untouched because no pattern matched —
  // leakCheck must flag it.
  assert.equal(leakCheck(output), true);
});

test('Leak: legacy underscore-bracketed sentinel is rejected', () => {
  const input = '<p>__TH_IF__paymentsEnabled__</p>';
  const output = applyThymeleafBridge(input);
  assert.equal(leakCheck(output), true);
});

test('Leak: legacy HTML-comment sentinel is rejected', () => {
  const input = '<p><!--TH:if:paymentsEnabled--></p>';
  const output = applyThymeleafBridge(input);
  assert.equal(leakCheck(output), true);
});

// --- Realistic templates ---------------------------------------------------

test('Realistic: Each with i18n + variable mix', () => {
  const input =
    '<table><th-block data-th-each="item:items">' +
    '<tr><td>[[#{booking.master}]]: [[${item.masterName}]]</td></tr>' +
    '</th-block></table>';
  const output = applyThymeleafBridge(input);
  const expected =
    '<table><th:block th:each="item : ${items}">' +
    '<tr><td>[[#{booking.master}]]: [[${item.masterName}]]</td></tr>' +
    '</th:block></table>';
  assert.equal(output, expected);
  assert.equal(leakCheck(output), false);
});

// --- Fuzz: 1000 random valid inputs must round-trip cleanly ---------------

const SAFE_CHARS = 'abcdefghijklmnopqrstuvwxyz';
const POSITIONS = ['var', 'i18n', 'show', 'hide', 'each', 'plain'];

function randomKey(rng) {
  const len = 3 + Math.floor(rng() * 6);
  let s = SAFE_CHARS[Math.floor(rng() * SAFE_CHARS.length)];
  for (let i = 1; i < len; i++) {
    const r = rng();
    s += r < 0.85 ? SAFE_CHARS[Math.floor(rng() * SAFE_CHARS.length)] : '.';
    if (s.endsWith('..')) s = s.slice(0, -1);
  }
  return s.replace(/^\./, 'k').replace(/\.$/, 'v');
}

function makeRng(seed) {
  // Deterministic LCG so fuzz runs are reproducible across machines.
  let state = seed >>> 0;
  return () => {
    state = (state * 1664525 + 1013904223) >>> 0;
    return state / 0x100000000;
  };
}

function emit(position, rng) {
  switch (position) {
    case 'var':
      return `[[\${${randomKey(rng)}}]]`;
    case 'i18n':
      return `[[#{${randomKey(rng)}}]]`;
    case 'show':
      return `<th-block data-th-if="${randomKey(rng)}"><span>x</span></th-block>`;
    case 'hide':
      return `<th-block data-th-unless="${randomKey(rng)}"><span>x</span></th-block>`;
    case 'each':
      return `<th-block data-th-each="${randomKey(rng).slice(0, 3)}:${randomKey(rng)}"><span>x</span></th-block>`;
    case 'plain':
      return '<p>plain text ' + randomKey(rng) + '</p>';
  }
  return '';
}

test('Fuzz: 1000 random bridge inputs leak-free', () => {
  const rng = makeRng(0xc0ffee);
  for (let i = 0; i < 1000; i++) {
    const depth = 1 + Math.floor(rng() * 3);
    let input = '<body>';
    for (let d = 0; d < depth; d++) {
      const pos = POSITIONS[Math.floor(rng() * POSITIONS.length)];
      input += emit(pos, rng);
    }
    input += '</body>';
    const output = applyThymeleafBridge(input);
    if (leakCheck(output)) {
      throw new Error(`Leak at iteration ${i}: input=${input.slice(0, 200)} output=${output.slice(0, 200)}`);
    }
  }
});

// --- Report ---------------------------------------------------------------

process.stdout.write(`\n${passed} passed, ${failed} failed\n`);
process.exit(failed > 0 ? 1 : 0);
