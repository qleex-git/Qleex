#!/usr/bin/env node
// Generate button-color variants of new-device-login__v2k-preview.html for
// design comparison. Outputs 5 standalone HTML files + a comparison index
// that loads all 5 in iframes side-by-side.

import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const here = path.dirname(fileURLToPath(import.meta.url));
const repo = path.resolve(here, '..');
const previewsDir = path.join(repo, 'build', 'email-previews');
const source = fs.readFileSync(
  path.join(previewsDir, 'new-device-login__v2k-preview.html'),
  'utf8',
);

const PINK_FILL = '#B91D6E';
const PINK_RGBA = 'rgba(185, 29, 110, 0.35)';

/**
 * @typedef {Object} Variant
 * @property {string} id       slug for filename
 * @property {string} title    human-readable label
 * @property {string} fill     button background hex (or 'transparent' for outline)
 * @property {string} text     button text color
 * @property {string} shadowRgba  rgba for shadow under button
 * @property {string} [border]    optional border CSS (for outline variant)
 * @property {string} [vmlExtras] extra VML attrs for Outlook (for outline)
 * @property {string} description
 */

/** @type {Variant[]} */
const variants = [
  {
    id: '1-charcoal',
    title: 'Charcoal (brand dark)',
    fill: '#1A1625',
    text: '#FFFFFF',
    shadowRgba: 'rgba(26, 22, 37, 0.35)',
    description: 'Нейтральный, серьёзный. Бренд-цвет основного текста.',
  },
  {
    id: '2-burgundy',
    title: 'Burgundy / wine',
    fill: '#7D2049',
    text: '#FFFFFF',
    shadowRgba: 'rgba(125, 32, 73, 0.35)',
    description: 'Утончённая тревога. Тёмный red-violet, родственный primary #7C3AED.',
  },
  {
    id: '3-brick',
    title: 'Brick',
    fill: '#B23A48',
    text: '#FFFFFF',
    shadowRgba: 'rgba(178, 58, 72, 0.35)',
    description: 'Приглушённый предупреждающий. Не «розовый», но и не чистый красный.',
  },
  {
    id: '4-outline-violet',
    title: 'Outline violet (ghost)',
    fill: '#FFFFFF',
    text: '#7C3AED',
    shadowRgba: 'rgba(124, 58, 237, 0.15)',
    border: '2px solid #7C3AED',
    description: 'Минимальная визуальная нагрузка. Reduce-pressure UX.',
  },
  {
    id: '5-gold-dark',
    title: 'Gold-dark (brand accent)',
    fill: '#B8960C',
    text: '#FFFFFF',
    shadowRgba: 'rgba(184, 150, 12, 0.35)',
    description: 'On-brand тревога через золотой акцент. Возможный конфликт с золотом small-caps — посмотреть в контексте.',
  },
];

function replaceButtonColor(html, v) {
  let out = html;
  // VML (Outlook) fillcolor
  out = out.replaceAll(`fillcolor="${PINK_FILL}"`, `fillcolor="${v.fill}"`);
  // Modern <a> background-color
  out = out.replaceAll(`background-color:${PINK_FILL}`, `background-color:${v.fill}`);
  // shadow rgba
  out = out.replaceAll(PINK_RGBA, v.shadowRgba);
  // Text color: pink button used #FFFFFF for text. For the outline variant we
  // need to flip the text from white to violet. We do this with a marker style
  // injection rather than a brittle string-replace because the existing color
  // appears in many places (links, etc.).
  if (v.border) {
    out = out.replace(
      /<a href="[^"]*"\s+target="_blank"[^>]*style="background-color:#FFFFFF;color:#FFFFFF;([^"]+)"/,
      `<a href="https://qleex.com/account/recovery?reason=new-device" target="_blank" rel="noopener noreferrer" style="background-color:#FFFFFF;color:${v.text};$1;border:${v.border};box-sizing:border-box;line-height:48px"`,
    );
    // Also patch the Outlook VML to render a stroked rect with white fill.
    out = out.replace(
      /<v:roundrect[^>]*fillcolor="#FFFFFF"[^>]*>/,
      `<v:roundrect xmlns:v="urn:schemas-microsoft-com:vml" xmlns:w="urn:schemas-microsoft-com:office:word" href="https://qleex.com/account/recovery?reason=new-device" style="height:52px;width:280px;v-text-anchor:middle;" arcsize="50%" stroke="t" strokecolor="#7C3AED" strokeweight="2px" fillcolor="#FFFFFF">`,
    );
    // Centre text color in VML for outline must be violet too.
    out = out.replace(
      /<center style="color:#FFFFFF;font-family:Arial, sans-serif;font-size:16px;font-weight:bold;">Это был не я<\/center>/,
      `<center style="color:#7C3AED;font-family:Arial, sans-serif;font-size:16px;font-weight:bold;">Это был не я</center>`,
    );
  }
  return out;
}

const builtFiles = [];
for (const v of variants) {
  const html = replaceButtonColor(source, v);
  const out = path.join(previewsDir, `new-device-login__btn-${v.id}.html`);
  fs.writeFileSync(out, html);
  builtFiles.push({ ...v, file: path.basename(out) });
  console.log(`wrote ${path.relative(repo, out)}`);
}

// Build comparison index — iframes side by side with labels.
const indexHtml = `<!doctype html>
<html lang="ru">
<head>
  <meta charset="utf-8" />
  <title>Qleex — security CTA button variants</title>
  <style>
    body {
      font-family: 'Inter', -apple-system, BlinkMacSystemFont, sans-serif;
      margin: 0; padding: 32px 24px 64px 24px;
      background: linear-gradient(180deg, #EEE7FB 0%, #FAFAF8 320px);
      color: #1A1625;
    }
    h1 { margin: 0 0 8px 0; font-family: 'Lora', Georgia, serif; font-weight: 600; }
    p.lead { margin: 0 0 32px 0; color: #6B5F85; max-width: 760px; }
    .grid {
      display: grid;
      grid-template-columns: repeat(auto-fit, minmax(360px, 1fr));
      gap: 24px;
    }
    .tile {
      background: #FFFFFF; border: 1px solid #EAE3F2; border-radius: 16px;
      box-shadow: 0 4px 16px rgba(26,22,37,0.04);
      overflow: hidden; display: flex; flex-direction: column;
    }
    .tile-head { padding: 16px 20px; border-bottom: 1px solid #F0ECF5; }
    .tile-title { font-weight: 700; font-size: 14px; margin: 0; }
    .tile-desc { margin: 4px 0 0 0; font-size: 12px; color: #6B5F85; line-height: 18px; }
    .tile-swatch {
      display: inline-block; width: 14px; height: 14px; border-radius: 4px;
      vertical-align: middle; margin-right: 6px; border: 1px solid rgba(0,0,0,0.08);
    }
    iframe { width: 100%; border: 0; height: 1100px; }
    .footer-note { margin-top: 32px; color: #6B5F85; font-size: 13px; max-width: 760px; }
  </style>
</head>
<body>
  <h1>Security CTA — варианты цвета кнопки «Это был не я»</h1>
  <p class="lead">
    Текущий цвет — <code>pink #B91D6E</code> — слишком «праздничный» для destructive recovery action.
    Ниже 5 кандидатов. Каждый рендерит полный шаблон <code>new-device-login</code>, чтобы оценить цвет в контексте.
  </p>
  <div class="grid">
${builtFiles
  .map(
    (v) => `    <div class="tile">
      <div class="tile-head">
        <p class="tile-title"><span class="tile-swatch" style="background:${v.fill};${v.border ? `border:${v.border}` : ''}"></span>${v.title} — <code>${v.fill}</code></p>
        <p class="tile-desc">${v.description}</p>
      </div>
      <iframe src="${v.file}" title="${v.title}"></iframe>
    </div>`,
  )
  .join('\n')}
  </div>
  <p class="footer-note">
    Все варианты — отдельные HTML-файлы (<code>new-device-login__btn-*.html</code>) в этом же каталоге, на случай если хочешь открыть в полный экран или сравнить в DevTools dark-mode emulation.
  </p>
</body>
</html>
`;

const indexPath = path.join(previewsDir, 'new-device-login__btn-variants-index.html');
fs.writeFileSync(indexPath, indexHtml);
console.log(`\nwrote ${path.relative(repo, indexPath)} (open this to compare)`);
