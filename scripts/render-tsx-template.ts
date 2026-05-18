// Tiny helper invoked by scripts/build-email-templates.js (one process per
// template). Dynamic-imports the .tsx component default export, renders it
// via @react-email/render, and writes the resulting HTML to stdout.
//
// Lives in its own process because the parent build script is CommonJS
// (no top-level await; no TypeScript transpilation). Spawning `tsx` here
// gives us a TS-aware ESM context for the dynamic import + render call
// without forcing the entire build script onto an ESM/TS toolchain.
//
// Usage:
//   tsx scripts/render-tsx-template.ts <abs-path-to-template.tsx>

import { render } from '@react-email/render';
import { createElement } from 'react';
import type { ReactElement } from 'react';
import { pathToFileURL } from 'node:url';

interface TemplateModule {
  default: () => unknown;
}

async function main(): Promise<void> {
  const tsxPath = process.argv[2];
  if (!tsxPath) {
    process.stderr.write('render-tsx-template: missing template path argument\n');
    process.exit(2);
  }

  let mod: TemplateModule;
  try {
    mod = (await import(pathToFileURL(tsxPath).toString())) as TemplateModule;
  } catch (e) {
    const msg = e instanceof Error ? `${e.message}\n${e.stack ?? ''}` : String(e);
    process.stderr.write(`render-tsx-template: failed to import ${tsxPath}\n${msg}\n`);
    process.exit(3);
  }

  if (typeof mod.default !== 'function') {
    process.stderr.write(
      `render-tsx-template: ${tsxPath} has no default export (expected a React component function)\n`,
    );
    process.exit(4);
  }

  const Component = mod.default;
  let html: string;
  try {
    // `pretty: false` for deterministic, smaller output. `plainText: false`
    // ensures we get HTML (the .txt companions live separately under
    // templates/email/ — see EmailTemplateRenderer KDoc).
    const element: ReactElement = createElement(Component as never);
    html = await render(element, { pretty: false, plainText: false });
  } catch (e) {
    const msg = e instanceof Error ? `${e.message}\n${e.stack ?? ''}` : String(e);
    process.stderr.write(`render-tsx-template: render failed for ${tsxPath}\n${msg}\n`);
    process.exit(5);
  }

  process.stdout.write(html);
}

main().catch((e: unknown) => {
  const msg = e instanceof Error ? `${e.message}\n${e.stack ?? ''}` : String(e);
  process.stderr.write(`render-tsx-template: unexpected error\n${msg}\n`);
  process.exit(1);
});
