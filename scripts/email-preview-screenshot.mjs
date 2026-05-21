#!/usr/bin/env node
// Render light + dark screenshots of an email preview HTML via Playwright.
//
// Usage: node scripts/email-preview-screenshot.mjs <template-name>
//   template-name = file stem under build/email-previews/, e.g. magic-link-login__v2k-preview
//
// Writes:
//   build/email-previews/screenshots/<template-name>__light.png
//   build/email-previews/screenshots/<template-name>__dark.png
//
// Playwright is borrowed from sibling repo qleex-web's node_modules to avoid
// a duplicate devDependency in Qleex (Java/Spring repo; no JS runtime install).

import { createRequire } from 'node:module';
import { fileURLToPath, pathToFileURL } from 'node:url';
import path from 'node:path';
import fs from 'node:fs';

const here = path.dirname(fileURLToPath(import.meta.url));
const repo = path.resolve(here, '..');
const webRepo = path.resolve(repo, '..', 'qleex-web');
const require_ = createRequire(path.join(webRepo, 'package.json'));
const { chromium } = require_('playwright');

const templateName = process.argv[2];
if (!templateName) {
  console.error('usage: node scripts/email-preview-screenshot.mjs <template-name>');
  console.error('  e.g. magic-link-login__v2k-preview');
  process.exit(2);
}

const previewsDir = path.join(repo, 'build', 'email-previews');
const previewPath = path.join(previewsDir, `${templateName}.html`);
if (!fs.existsSync(previewPath)) {
  console.error(`preview not found: ${previewPath}`);
  process.exit(1);
}

const outDir = path.join(previewsDir, 'screenshots');
fs.mkdirSync(outDir, { recursive: true });

const url = pathToFileURL(previewPath).href;

async function shoot(colorScheme) {
  const browser = await chromium.launch();
  const ctx = await browser.newContext({
    viewport: { width: 720, height: 1400 },
    deviceScaleFactor: 2,
    colorScheme,
  });
  const page = await ctx.newPage();
  await page.goto(url, { waitUntil: 'networkidle' });
  // Give Lora webfont a beat to settle (we load Google Fonts via <link>).
  await page.waitForTimeout(800);

  const outPath = path.join(outDir, `${templateName}__${colorScheme}.png`);
  await page.screenshot({ path: outPath, fullPage: true, type: 'png' });
  await browser.close();
  console.log(`wrote ${path.relative(repo, outPath)}`);
}

await shoot('light');
await shoot('dark');
