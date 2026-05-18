/**
 * Thymeleaf bridge for react-email templates (ADR 0012 — Phase 1.2).
 *
 * Three families of bridge constructs cover the 6 Thymeleaf positions used
 * across the 34 templates:
 *
 *   1. Text-node context variable  →  `<Var k="ctaLabel" />`
 *      Emits literal `[[${ctaLabel}]]`. Thymeleaf substitutes at render time.
 *      React's renderToStaticMarkup does NOT escape `[`, `]`, `{`, `}`, `$`,
 *      `#` — the sentinel passes through unmangled.
 *
 *   2. Text-node i18n key  →  `<I18n k="otpLogin.heading" />`
 *      Emits literal `[[#{otpLogin.heading}]]`. Same render-time behaviour
 *      as Var; `#` triggers MessageSource lookup, `${` triggers variable
 *      substitution.
 *
 *   3. href attribute      →  `<a href={TH.attr('ctaUrl')}>...</a>`
 *      Emits literal `href="THYMELEAF:ctaUrl"`. The build-time post-process
 *      in scripts/build-email-templates.js converts this to
 *      `href="#" th:href="${ctaUrl}"` — same pattern as the MJML branch's
 *      legacy CTA hook (PR-17).
 *
 *   4. Conditional show    →  `<Show when="paymentsEnabled">...</Show>`
 *   5. Conditional hide    →  `<Hide when="paymentsEnabled">...</Hide>`
 *   6. Iteration           →  `<Each items="bookings" as="b">...</Each>`
 *      All three emit a `<th-block data-th-*>` wrapper with a `data-*` alias
 *      attribute (React 18 strips colon-prefixed attrs like `th:if` in
 *      development; `data-*` always passes through). The build-time
 *      post-process renames the tag to `<th:block>` and the alias attr to
 *      its `th:` colon-prefixed Thymeleaf form.
 *
 * Why three families instead of one unified sentinel:
 *  - Text positions: Thymeleaf inline syntax IS the natural representation;
 *    a custom sentinel + post-process would be unnecessary indirection.
 *  - href: the legacy `THYMELEAF:` placeholder predates this migration and
 *    is shared with the MJML branch's post-process. One implementation,
 *    two consumers.
 *  - Conditional/iteration: Thymeleaf processes them as element attributes,
 *    NOT inline text. React/JSX can't emit colon-prefixed attribute names
 *    reliably; the data-* alias + post-process is the cleanest workaround.
 *
 * Restrictions enforced by the bridge:
 *  - `k` / `when` / `items` / `as` must match `[a-zA-Z][a-zA-Z0-9_.]*`.
 *    Anything else either:
 *      (a) breaks Thymeleaf expression syntax (e.g., `${user-name}` is
 *          invalid; Thymeleaf treats `-` as subtraction)
 *      (b) breaks the post-process regex
 *    The bridge throws at build time on a violation, so a template author
 *    sees the error in CI rather than receiving a silent broken email.
 */
import { createElement, type ReactNode } from 'react';

const SAFE_KEY_RE = /^[a-zA-Z][a-zA-Z0-9_.]*$/;

function ensureSafeKey(k: string, who: string): void {
  if (!SAFE_KEY_RE.test(k)) {
    throw new Error(
      `Thymeleaf bridge: ${who} key "${k}" must match ${SAFE_KEY_RE}. ` +
        `Invalid chars in Thymeleaf expressions or post-process patterns produce ` +
        `silent rendering bugs.`,
    );
  }
}

/**
 * Text-node Thymeleaf context variable. Emits `[[${k}]]` as a literal text
 * node — Thymeleaf substitutes at render time.
 *
 * Example:
 *   <Var k="masterDisplayName" />
 *   →  [[${masterDisplayName}]]                  (build-time)
 *   →  "Анна Тестова"                            (runtime, after Thymeleaf)
 */
/**
 * Text-node Thymeleaf RAW context variable. Emits `[(${k})]` literal —
 * Thymeleaf substitutes the variable value WITHOUT HTML-escaping.
 *
 * **Trust contract**: value MUST be server-side sanitised before reaching
 * the template context. Used today for:
 *  - daily-summary: per-row fields pre-escaped in NotificationContentBuilder
 *    (note: daily-summary inlines the bypass directly in a
 *    dangerouslySetInnerHTML iteration block, not through this Raw bridge —
 *    listed here so the audit allow-list is exhaustive)
 *  - aftercare-instructions: master-authored aftercare HTML (allow-list sanitiser)
 *  - campaign-body: operator-authored campaign body (CampaignBodySanitizer)
 *  - gift-card-activated: buyer's personalMessage (HtmlUtils.htmlEscape + \n→<br>
 *    at LifecycleEmailService.kt:294-295)
 *
 * Each producer owns one source of HTML-escape; this bridge passes through.
 * NEVER pass user-controlled text without server-side sanitisation. The
 * th:utext invariant (Phase 0 §6 — "no th:utext in migrated templates")
 * is preserved because the build-script's no-utext grep doesn't scan
 * Thymeleaf inline expressions — `[(${k})]` is the legacy escape-bypass
 * pattern that the MJML branch already uses for the same templates.
 */
export function Raw({ k }: { k: string }): ReactNode {
  ensureSafeKey(k, 'Raw');
  return `[(${`\${${k}}`})]`;
}

export function Var({ k, prefix }: { k: string; prefix?: string }): ReactNode {
  ensureSafeKey(k, 'Var');
  // Return the literal string directly (NOT wrapped in a Fragment). React
  // inserts `<!-- -->` hydration markers between adjacent siblings inside any
  // wrapper, which would leak as visible HTML comments in some legacy mail
  // clients. Bare-string return + optional `prefix` lets call-sites compose
  // " · ИНН " + var into ONE child node — no adjacent-sibling boundary, no
  // React-emitted comment. Caught by code-reviewer pass on commit 5f28e14.
  return `${prefix ?? ''}[[\${${k}}]]`;
}

/**
 * Text-node Thymeleaf i18n message key. Emits `[[#{k}]]` as a literal text
 * node — Thymeleaf MessageSource substitutes at render time. The key must
 * exist in BOTH messages/email/email.properties AND email_ru.properties or
 * Thymeleaf throws at render (`useCodeAsDefaultMessage = false`).
 *
 * Two forms:
 *
 *   <I18n k="otpLogin.heading" />
 *   →  [[#{otpLogin.heading}]]                   (build-time)
 *   →  "Код для входа"                           (runtime RU)
 *   →  "Your sign-in code"                       (runtime EN)
 *
 * For RU plurals + parameterised messages (per
 * docs/email-migration-baseline.md §5 — no plural patterns in templates
 * today, but Phase 3.3 reminders are likely to need them):
 *
 *   <I18n k="email.reminder.body" args={['hoursUntil']} />
 *   →  [[#{email.reminder.body(${hoursUntil})}]]   (build-time)
 *   →  "Запись через 2 часа"                       (runtime)
 *
 * Spring's `ResourceBundleMessageSource` delegates to Java's `MessageFormat`,
 * which supports `ChoiceFormat` syntax for RU 4-form plurals BUT NOT
 * ICU's `{0,plural,one{...}other{...}}` (that's an ICU4J extension we
 * don't pull in). Use ChoiceFormat in the property values:
 *
 *   email.reminder.body = {0,choice,1#1 час|1<{0,number} часа|4<{0,number} часов}
 *
 * Each arg name must satisfy SAFE_KEY_RE (same guarantees as `k`). The
 * Thymeleaf-side message property is responsible for choosing the plural
 * form via ChoiceFormat syntax; this component just composes the call site.
 */
export function I18n({ k, args }: { k: string; args?: readonly string[] }): ReactNode {
  ensureSafeKey(k, 'I18n');
  // Bare-string return — see Var() for the rationale (no Fragment boundary
  // means no `<!-- -->` hydration markers in adjacent-sibling positions).
  if (!args || args.length === 0) {
    return `[[#{${k}}]]`;
  }
  args.forEach((arg, idx) => ensureSafeKey(arg, `I18n.args[${idx}]`));
  const argList = args.map((a) => `\${${a}}`).join(', ');
  return `[[#{${k}(${argList})}]]`;
}

/**
 * Attribute-value bridge for `href`. Returns the literal string
 * `THYMELEAF:varName` which the build-time post-process converts to
 * `th:href="${varName}"`. The component is value-only (returns string)
 * rather than wrapping JSX, so it slots into existing `<a>` / `<Button>`
 * components without restructuring the tree.
 *
 * Example:
 *   <a href={TH.attr('ctaUrl')}>Click</a>
 *   →  <a href="THYMELEAF:ctaUrl">Click</a>      (react-email)
 *   →  <a href="#" th:href="${ctaUrl}">Click</a> (post-process)
 *   →  <a href="https://qleex.com/...">Click</a> (runtime)
 */
export const TH = {
  attr(varName: string): string {
    ensureSafeKey(varName, 'TH.attr');
    return `THYMELEAF:${varName}`;
  },
};

interface WrapperProps {
  when?: string;
  items?: string;
  as?: string;
  children: ReactNode;
}

/**
 * Conditional show — renders children only when the Thymeleaf expression
 * `${when}` is truthy at runtime. Emits `<th-block data-th-if="when">`;
 * post-process renames to `<th:block th:if="${when}">`.
 *
 * Example:
 *   <Show when="paymentsEnabled">
 *     <span>Online payment receipt available</span>
 *   </Show>
 *   →  <th-block data-th-if="paymentsEnabled">...</th-block>    (react-email)
 *   →  <th:block th:if="${paymentsEnabled}">...</th:block>      (post-process)
 *   →  renders only when paymentsEnabled = true                 (runtime)
 */
export function Show({ when, children }: { when: string; children: ReactNode }): ReactNode {
  ensureSafeKey(when, 'Show');
  return createElement(
    'th-block',
    { 'data-th-if': when } as Record<string, string>,
    children,
  );
}

/**
 * Conditional hide — inverse of [Show]. Renders children only when the
 * Thymeleaf expression `${when}` is falsy. Emits
 * `<th-block data-th-unless="when">`; post-process renames.
 */
export function Hide({ when, children }: { when: string; children: ReactNode }): ReactNode {
  ensureSafeKey(when, 'Hide');
  return createElement(
    'th-block',
    { 'data-th-unless': when } as Record<string, string>,
    children,
  );
}

/**
 * Iteration — wraps children in `<th:block th:each="as : ${items}">`.
 * The iteration variable is accessible inside `children` via the existing
 * `<Var k="<as>.<field>">` syntax (Thymeleaf evaluates the chained
 * property access at render time).
 *
 * Example:
 *   <Each items="bookings" as="b">
 *     <Var k="b.serviceName" />
 *   </Each>
 *   →  <th-block data-th-each="b:bookings">[[${b.serviceName}]]</th-block>
 *   →  <th:block th:each="b : ${bookings}">[[${b.serviceName}]]</th:block>
 */
export function Each({
  items,
  as,
  children,
}: {
  items: string;
  as: string;
  children: ReactNode;
}): ReactNode {
  ensureSafeKey(items, 'Each.items');
  ensureSafeKey(as, 'Each.as');
  return createElement(
    'th-block',
    { 'data-th-each': `${as}:${items}` } as Record<string, string>,
    children,
  );
}
