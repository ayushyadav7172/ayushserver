'use strict';

/**
 * Pure-JS SVG <path> vector glyph watermark renderer.
 *
 * Sharp's WebAssembly build (@img/sharp-wasm32 / resvg) has no system fontdb
 * or @font-face loader, so SVG <text> elements render 0 pixels on Termux and
 * Android APK builds. Rendering text as geometric SVG <path> strokes guarantees
 * crisp, resolution-independent watermarks on every platform with zero fonts.
 */

// Normalized vertical metrics: top cap=1, x-height=3.8, baseline=9, descender=11.
const GLYPHS = {
  // Space
  ' ': { w: 3.6, d: '' },

  // Uppercase A-Z
  A: { w: 6.4, d: 'M0.6,9 L3.2,1.1 L5.8,9 M1.4,6.4 L5.0,6.4' },
  B: { w: 6.0, d: 'M1,9 L1,1 L3.7,1 C5.3,1 5.3,4.8 3.6,4.8 L1,4.8 M3.6,4.8 C5.6,4.8 5.6,9 3.8,9 L1,9' },
  C: { w: 6.0, d: 'M5.4,2.4 C4.6,1.1 1.1,0.9 1.1,5 C1.1,9.1 4.6,8.9 5.4,7.6' },
  D: { w: 6.2, d: 'M1,9 L1,1 L3.3,1 C5.8,1 5.8,9 3.3,9 L1,9' },
  E: { w: 5.4, d: 'M4.8,1 L1,1 L1,9 L4.8,9 M1,4.9 L4.2,4.9' },
  F: { w: 5.2, d: 'M4.6,1 L1,1 L1,9 M1,4.9 L4.0,4.9' },
  G: { w: 6.4, d: 'M5.5,2.3 C4.6,1 1.1,0.9 1.1,5 C1.1,9.1 4.8,9.1 5.5,7.4 L5.5,5.3 L3.6,5.3' },
  H: { w: 6.2, d: 'M1,1 L1,9 M5.2,1 L5.2,9 M1,4.9 L5.2,4.9' },
  I: { w: 2.8, d: 'M1.4,1 L1.4,9 M0.4,1 L2.4,1 M0.4,9 L2.4,9' },
  J: { w: 5.2, d: 'M4.2,1 L4.2,6.8 C4.2,9.2 1.0,9.3 0.9,7.1' },
  K: { w: 5.8, d: 'M1,1 L1,9 M5.0,1 L1.1,5.2 L5.2,9' },
  L: { w: 5.2, d: 'M1,1 L1,9 L4.7,9' },
  M: { w: 7.4, d: 'M0.9,9 L0.9,1 L3.7,6.3 L6.5,1 L6.5,9' },
  N: { w: 6.2, d: 'M1,9 L1,1 L5.2,9 L5.2,1' },
  O: { w: 6.6, d: 'M3.3,1 C6.0,1 6.0,9 3.3,9 C0.6,9 0.6,1 3.3,1 Z' },
  P: { w: 5.8, d: 'M1,9 L1,1 L3.7,1 C5.6,1 5.6,5.2 3.7,5.2 L1,5.2' },
  Q: { w: 6.6, d: 'M3.3,1 C6.0,1 6.0,9 3.3,9 C0.6,9 0.6,1 3.3,1 Z M3.9,7.1 L5.8,9.4' },
  R: { w: 6.0, d: 'M1,9 L1,1 L3.7,1 C5.5,1 5.5,5.0 3.7,5.0 L1,5.0 M3.5,5.0 L5.3,9' },
  S: { w: 5.8, d: 'M5.0,2.2 C4.3,0.9 1.2,0.9 1.2,2.8 C1.2,4.9 5.2,4.7 5.2,7.1 C5.2,9.2 1.5,9.3 0.9,7.7' },
  T: { w: 5.8, d: 'M0.5,1 L5.3,1 M2.9,1 L2.9,9' },
  U: { w: 6.2, d: 'M1,1 L1,6.5 C1,9.3 5.2,9.3 5.2,6.5 L5.2,1' },
  V: { w: 6.2, d: 'M0.7,1 L3.1,9 L5.5,1' },
  W: { w: 8.2, d: 'M0.7,1 L2.3,9 L4.1,3.2 L5.9,9 L7.5,1' },
  X: { w: 6.0, d: 'M0.9,1 L5.1,9 M5.1,1 L0.9,9' },
  Y: { w: 6.0, d: 'M0.8,1 L3.0,5.2 L5.2,1 M3.0,5.2 L3.0,9' },
  Z: { w: 5.8, d: 'M0.9,1 L5.0,1 L0.9,9 L5.0,9' },

  // Lowercase a-z
  a: { w: 5.4, d: 'M1.2,4.4 C2.0,3.5 4.4,3.5 4.4,5.4 L4.4,9 M4.4,6.4 C2.0,6.2 0.9,7.0 0.9,8.0 C0.9,9.2 3.3,9.3 4.4,8.0' },
  b: { w: 5.6, d: 'M1,1 L1,9 M1,5.4 C1.5,3.7 4.7,3.6 4.7,6.4 C4.7,9.2 1.5,9.2 1,7.5' },
  c: { w: 5.0, d: 'M4.3,4.7 C3.6,3.5 0.9,3.6 0.9,6.4 C0.9,9.2 3.6,9.2 4.3,8.0' },
  d: { w: 5.6, d: 'M4.6,1 L4.6,9 M4.6,5.4 C4.1,3.7 0.9,3.6 0.9,6.4 C0.9,9.2 4.1,9.2 4.6,7.5' },
  e: { w: 5.4, d: 'M1.0,6.3 L4.6,6.3 C4.6,3.6 1.0,3.6 1.0,6.4 C1.0,9.2 3.8,9.2 4.5,8.2' },
  f: { w: 3.8, d: 'M3.5,1.4 C2.5,0.8 1.7,1.4 1.7,2.8 L1.7,9 M0.6,4.2 L3.2,4.2' },
  g: { w: 5.6, d: 'M4.6,4.1 L4.6,9.2 C4.6,11.3 1.7,11.3 1.1,10.2 M4.6,5.4 C4.1,3.7 0.9,3.6 0.9,6.4 C0.9,9.1 4.1,9.1 4.6,7.4' },
  h: { w: 5.6, d: 'M1,1 L1,9 M1,5.6 C1.6,3.6 4.6,3.7 4.6,5.8 L4.6,9' },
  i: { w: 2.6, d: 'M1.3,1.8 L1.3,1.9 M1.3,4.0 L1.3,9' },
  j: { w: 3.2, d: 'M2.0,1.8 L2.0,1.9 M2.0,4.0 L2.0,9.4 C2.0,11.1 0.6,11.2 0.4,10.3' },
  k: { w: 5.2, d: 'M1,1 L1,9 M4.4,4.0 L1.1,6.6 L4.6,9' },
  l: { w: 2.6, d: 'M1.3,1 L1.3,9' },
  m: { w: 8.0, d: 'M1,9 L1,4.0 M1,5.3 C1.5,3.7 4.0,3.7 4.0,5.5 L4.0,9 M4.0,5.3 C4.5,3.7 7.0,3.7 7.0,5.5 L7.0,9' },
  n: { w: 5.6, d: 'M1,9 L1,4.0 M1,5.5 C1.6,3.6 4.6,3.7 4.6,5.8 L4.6,9' },
  o: { w: 5.6, d: 'M2.8,3.8 C5.0,3.8 5.0,9.0 2.8,9.0 C0.6,9.0 0.6,3.8 2.8,3.8 Z' },
  p: { w: 5.6, d: 'M1,11.0 L1,4.0 M1,5.4 C1.5,3.7 4.7,3.6 4.7,6.4 C4.7,9.2 1.5,9.2 1,7.5' },
  q: { w: 5.6, d: 'M4.6,11.0 L4.6,4.0 M4.6,5.4 C4.1,3.7 0.9,3.6 0.9,6.4 C0.9,9.2 4.1,9.2 4.6,7.5' },
  r: { w: 4.0, d: 'M1,9 L1,4.0 M1,5.6 C1.5,4.0 2.6,3.8 3.5,4.3' },
  s: { w: 4.8, d: 'M4.0,4.6 C3.4,3.6 1.0,3.7 1.0,4.9 C1.0,6.3 4.2,6.2 4.2,7.7 C4.2,9.1 1.4,9.2 0.8,8.1' },
  t: { w: 3.8, d: 'M1.7,1.8 L1.7,7.7 C1.7,8.9 2.5,9.2 3.3,8.8 M0.6,4.0 L3.1,4.0' },
  u: { w: 5.6, d: 'M1,4.0 L1,7.2 C1,9.3 4.6,9.3 4.6,7.0 L4.6,4.0 L4.6,9' },
  v: { w: 5.2, d: 'M0.7,4.0 L2.6,9 L4.5,4.0' },
  w: { w: 7.4, d: 'M0.7,4.0 L2.1,9 L3.7,5.2 L5.3,9 L6.7,4.0' },
  x: { w: 5.0, d: 'M0.8,4.0 L4.2,9 M4.2,4.0 L0.8,9' },
  y: { w: 5.2, d: 'M0.8,4.0 L2.6,8.8 M4.4,4.0 L2.1,10.2 C1.8,11.0 1.2,11.2 0.7,11.0' },
  z: { w: 4.8, d: 'M0.8,4.0 L4.1,4.0 L0.8,9 L4.1,9' },

  // Digits 0-9
  '0': { w: 5.8, d: 'M2.9,1 C5.3,1 5.3,9 2.9,9 C0.5,9 0.5,1 2.9,1 Z M1.5,7.4 L4.3,2.6' },
  '1': { w: 4.4, d: 'M1.2,2.4 L2.5,1 L2.5,9 M1.0,9 L3.8,9' },
  '2': { w: 5.6, d: 'M0.9,2.7 C1.2,0.8 4.7,0.8 4.7,3.1 C4.7,5.1 2.0,6.5 0.8,9 L4.9,9' },
  '3': { w: 5.6, d: 'M1.0,2.1 C1.8,0.8 4.7,1.0 4.7,2.9 C4.7,4.5 3.1,4.8 2.2,4.8 C3.6,4.8 4.9,5.5 4.9,7.1 C4.9,9.2 1.6,9.4 0.9,7.9' },
  '4': { w: 5.8, d: 'M4.2,9 L4.2,1 L0.7,6.6 L5.1,6.6' },
  '5': { w: 5.6, d: 'M4.6,1 L1.4,1 L1.2,4.6 C2.6,3.9 4.8,4.5 4.8,6.7 C4.8,9.1 1.8,9.4 0.9,8.0' },
  '6': { w: 5.6, d: 'M4.4,1.6 C3.4,0.8 1.0,1.4 1.0,5.4 C1.0,9.2 4.8,9.2 4.8,6.7 C4.8,4.3 1.4,4.3 1.0,6.3' },
  '7': { w: 5.4, d: 'M0.8,1 L4.8,1 L1.9,9' },
  '8': { w: 5.8, d: 'M2.9,1 C4.7,1 4.7,4.7 2.9,4.7 C1.1,4.7 1.1,1 2.9,1 Z M2.9,4.7 C5.1,4.7 5.1,9 2.9,9 C0.7,9 0.7,4.7 2.9,4.7 Z' },
  '9': { w: 5.6, d: 'M1.2,8.4 C2.2,9.2 4.6,8.6 4.6,4.6 C4.6,0.8 0.8,0.8 0.8,3.3 C0.8,5.7 4.2,5.7 4.6,3.7' },

  // Symbols & punctuation
  '©': { w: 8.6, d: 'M4.3,0.9 C7.2,0.9 7.2,9.1 4.3,9.1 C1.4,9.1 1.4,0.9 4.3,0.9 Z M5.5,3.7 C4.8,2.9 2.9,3.0 2.9,5.0 C2.9,7.0 4.8,7.1 5.5,6.3' },
  '®': { w: 8.6, d: 'M4.3,0.9 C7.2,0.9 7.2,9.1 4.3,9.1 C1.4,9.1 1.4,0.9 4.3,0.9 Z M3.0,7.0 L3.0,3.0 L4.5,3.0 C5.6,3.0 5.6,5.0 4.5,5.0 L3.0,5.0 M4.4,5.0 L5.6,7.0' },
  '™': { w: 8.2, d: 'M0.6,1.2 L3.4,1.2 M2.0,1.2 L2.0,4.6 M4.4,4.6 L4.4,1.2 L5.9,3.3 L7.4,1.2 L7.4,4.6' },
  '.': { w: 2.2, d: 'M1.1,8.7 L1.1,8.9' },
  ',': { w: 2.4, d: 'M1.3,8.5 L0.8,10.1' },
  ':': { w: 2.2, d: 'M1.1,4.6 L1.1,4.8 M1.1,8.7 L1.1,8.9' },
  ';': { w: 2.4, d: 'M1.2,4.6 L1.2,4.8 M1.3,8.5 L0.8,10.1' },
  '-': { w: 4.4, d: 'M0.8,5.4 L3.6,5.4' },
  '_': { w: 5.4, d: 'M0.5,9.5 L4.9,9.5' },
  '+': { w: 5.4, d: 'M2.7,3.0 L2.7,7.8 M0.5,5.4 L4.9,5.4' },
  '=': { w: 5.4, d: 'M0.7,4.2 L4.7,4.2 M0.7,6.6 L4.7,6.6' },
  '/': { w: 4.6, d: 'M3.8,1 L0.8,9.2' },
  '\\': { w: 4.6, d: 'M0.8,1 L3.8,9.2' },
  '|': { w: 2.2, d: 'M1.1,0.8 L1.1,9.4' },
  '!': { w: 2.4, d: 'M1.2,1.0 L1.2,6.4 M1.2,8.7 L1.2,8.9' },
  '?': { w: 5.2, d: 'M1.0,2.5 C1.3,0.9 4.3,0.9 4.3,2.8 C4.3,4.2 2.5,4.6 2.5,6.4 M2.5,8.7 L2.5,8.9' },
  '@': { w: 8.2, d: 'M5.5,4.3 C4.8,3.2 2.9,3.5 2.9,5.4 C2.9,7.1 4.8,7.3 5.5,6.1 L5.5,3.8 M5.5,6.1 C5.5,7.3 7.1,7.3 7.2,5.0 C7.3,1.2 1.0,1.0 1.0,5.2 C1.0,9.0 4.5,9.4 6.2,8.4' },
  '#': { w: 6.2, d: 'M2.2,1.4 L1.5,8.6 M4.7,1.4 L4.0,8.6 M0.8,3.8 L5.4,3.8 M0.5,6.4 L5.1,6.4' },
  '$': { w: 5.8, d: 'M2.9,0.5 L2.9,9.5 M4.8,2.4 C4.1,1.3 1.2,1.3 1.2,3.1 C1.2,5.0 4.9,4.8 4.9,6.9 C4.9,8.8 1.5,8.9 0.9,7.5' },
  '%': { w: 7.4, d: 'M6.2,1.2 L1.2,8.8 M1.8,1.5 C2.8,1.5 2.8,3.7 1.8,3.7 C0.8,3.7 0.8,1.5 1.8,1.5 Z M5.6,6.3 C6.6,6.3 6.6,8.5 5.6,8.5 C4.6,8.5 4.6,6.3 5.6,6.3 Z' },
  '&': { w: 6.4, d: 'M5.4,8.8 L1.5,3.7 C0.8,2.2 2.1,1.0 3.2,1.0 C4.4,1.0 4.8,2.5 3.4,3.8 L1.5,5.5 C0.6,6.5 1.0,9.0 3.0,9.0 C4.5,9.0 5.3,7.3 5.7,5.8' },
  '*': { w: 5.0, d: 'M2.5,2.0 L2.5,6.4 M0.7,3.1 L4.3,5.3 M4.3,3.1 L0.7,5.3' },
  '(': { w: 3.4, d: 'M2.6,0.8 C1.0,2.8 1.0,7.2 2.6,9.4' },
  ')': { w: 3.4, d: 'M0.8,0.8 C2.4,2.8 2.4,7.2 0.8,9.4' },
  '[': { w: 3.4, d: 'M2.6,0.8 L1.1,0.8 L1.1,9.4 L2.6,9.4' },
  ']': { w: 3.4, d: 'M0.8,0.8 L2.3,0.8 L2.3,9.4 L0.8,9.4' },
  '{': { w: 4.0, d: 'M2.8,0.8 C1.8,0.8 1.9,2.3 1.9,3.6 C1.9,4.6 1.0,5.0 0.8,5.0 C1.0,5.0 1.9,5.4 1.9,6.4 C1.9,7.7 1.8,9.4 2.8,9.4' },
  '}': { w: 4.0, d: 'M1.2,0.8 C2.2,0.8 2.1,2.3 2.1,3.6 C2.1,4.6 3.0,5.0 3.2,5.0 C3.0,5.0 2.1,5.4 2.1,6.4 C2.1,7.7 2.2,9.4 1.2,9.4' },
  '\'': { w: 2.2, d: 'M1.1,1.0 L1.0,3.2' },
  '"': { w: 3.8, d: 'M1.1,1.0 L1.0,3.2 M2.7,1.0 L2.6,3.2' },
  '<': { w: 5.2, d: 'M4.4,2.4 L1.0,5.0 L4.4,7.6' },
  '>': { w: 5.2, d: 'M0.8,2.4 L4.2,5.0 L0.8,7.6' },
  '~': { w: 5.8, d: 'M0.7,5.2 C1.8,3.8 2.8,3.8 3.2,5.2 C3.6,6.5 4.4,6.5 5.1,5.0' },
  '^': { w: 5.0, d: 'M0.8,3.8 L2.5,1.2 L4.2,3.8' },
  '•': { w: 3.4, d: 'M1.7,4.7 A0.5,0.5 0 1,1 1.69,4.7 Z' }
};

const FALLBACK_GLYPH = { w: 5.4, d: 'M1,2 L4.4,2 L4.4,8 L1,8 Z' };

const COLOR_STYLES = {
  white: {
    fg: (a) => `rgba(255,255,255,${a})`,
    halo: (a) => `rgba(0,0,0,${Math.min(0.75, a * 0.9)})`
  },
  black: {
    fg: (a) => `rgba(18,18,18,${a})`,
    halo: (a) => `rgba(255,255,255,${Math.min(0.72, a * 0.85)})`
  },
  gold: {
    fg: (a) => `rgba(255,196,0,${a})`,
    halo: (a) => `rgba(20,14,0,${Math.min(0.78, a * 0.95)})`
  }
};

/**
 * Translates an SVG sub-path string by `(dx, dy)` in normalized glyph space.
 */
function offsetGlyphPath(d, dx, dy) {
  if (!d) return '';
  let isX = true;
  return d.replace(/-?\d+(?:\.\d+)?/g, (numStr) => {
    const val = Number(numStr) + (isX ? dx : dy);
    isX = !isX;
    return Number(val.toFixed(2)).toString();
  });
}

function measureTextUnits(text, letterSpacingUnits = 0.85) {
  const chars = Array.from(String(text || ''));
  let total = 0;
  for (let i = 0; i < chars.length; i++) {
    const g = GLYPHS[chars[i]] || FALLBACK_GLYPH;
    total += g.w;
    if (i < chars.length - 1) total += letterSpacingUnits;
  }
  return Math.max(4, total);
}

function buildTextPathData(text, letterSpacingUnits = 0.85) {
  const chars = Array.from(String(text || ''));
  const parts = [];
  let cursorX = 0;
  for (let i = 0; i < chars.length; i++) {
    const g = GLYPHS[chars[i]] || FALLBACK_GLYPH;
    if (g.d) {
      parts.push(offsetGlyphPath(g.d, cursorX, 0));
    }
    cursorX += g.w + letterSpacingUnits;
  }
  return {
    pathData: parts.join(' '),
    widthUnits: Math.max(4, cursorX - letterSpacingUnits),
    heightUnits: 10
  };
}

/**
 * Builds an SVG watermark overlay Buffer sized cleanly to the target image.
 *
 * @param {object} params
 * @param {string} params.text
 * @param {number} params.imageWidth
 * @param {number} params.imageHeight
 * @param {string} [params.position='southeast']
 * @param {number} [params.opacity=0.45]
 * @param {string} [params.color='white']
 * @param {string} [params.size='medium']
 * @returns {{ svgBuffer: Buffer, gravity: string }}
 */
function buildWatermarkSvgOverlay({
  text,
  imageWidth,
  imageHeight,
  position = 'southeast',
  opacity = 0.45,
  color = 'white',
  size = 'medium'
}) {
  const imgW = Math.max(64, Math.round(Number(imageWidth) || 800));
  const imgH = Math.max(64, Math.round(Number(imageHeight) || 800));
  const alpha = Number.isFinite(Number(opacity)) ? Math.min(1, Math.max(0.1, Number(opacity))) : 0.45;
  const palette = COLOR_STYLES[String(color || 'white').toLowerCase()] || COLOR_STYLES.white;
  const sizeKey = String(size || 'medium').toLowerCase();
  const sizeFactor = sizeKey === 'small' ? 0.036 : (sizeKey === 'large' ? 0.072 : 0.052);
  const posKey = String(position || 'southeast').toLowerCase();

  const { pathData, widthUnits } = buildTextPathData(text);
  const baseDim = Math.max(120, Math.min(imgW, imgH));
  const padX = Math.max(8, Math.round(imgW * 0.032));
  const padY = Math.max(8, Math.round(imgH * 0.032));

  const fgColor = palette.fg(alpha.toFixed(3));
  const haloColor = palette.halo(alpha.toFixed(3));

  if (posKey === 'tile') {
    const unitScale = Math.max(1.2, Math.min(4.8, (baseDim * sizeFactor * 0.85) / 10));
    const textW = widthUnits * unitScale;
    const tileW = Math.max(Math.round(textW + baseDim * 0.14), Math.round(imgW / 3.2));
    const tileH = Math.max(Math.round(unitScale * 14 + baseDim * 0.14), Math.round(imgH / 3.5));

    const colStep = Math.min(imgW, tileW);
    const rowStep = Math.min(imgH, tileH);
    const cols = Math.max(1, Math.ceil(imgW / colStep) + 1);
    const rows = Math.max(1, Math.ceil(imgH / rowStep) + 1);

    const instances = [];
    for (let r = -1; r < rows; r++) {
      for (let c = -1; c < cols; c++) {
        const staggerX = (r % 2 !== 0) ? colStep * 0.5 : 0;
        const cx = Math.round(c * colStep + staggerX + colStep * 0.5);
        const cy = Math.round(r * rowStep + rowStep * 0.5);
        const tx = (-widthUnits * unitScale / 2).toFixed(2);
        const ty = (-5 * unitScale).toFixed(2);
        instances.push(
          `<g transform="translate(${cx},${cy}) rotate(-28) translate(${tx},${ty}) scale(${unitScale.toFixed(3)})">` +
          `<path d="${pathData}" fill="none" stroke="${haloColor}" stroke-width="2.15" stroke-linecap="round" stroke-linejoin="round"/>` +
          `<path d="${pathData}" fill="none" stroke="${fgColor}" stroke-width="1.05" stroke-linecap="round" stroke-linejoin="round"/>` +
          `</g>`
        );
      }
    }

    const svg = `<svg xmlns="http://www.w3.org/2000/svg" width="${imgW}" height="${imgH}">${instances.join('')}</svg>`;
    return { svgBuffer: Buffer.from(svg), gravity: 'center' };
  }

  if (posKey === 'diagonal') {
    const diagAvail = Math.sqrt(imgW * imgW + imgH * imgH) * 0.62;
    const rawHeightPx = Math.max(14, Math.min(96, baseDim * sizeFactor * 1.45));
    const unitScaleFromHeight = rawHeightPx / 10;
    const maxScaleForWidth = diagAvail / Math.max(4, widthUnits);
    const unitScale = Math.max(0.8, Math.min(unitScaleFromHeight, maxScaleForWidth));
    const tx = (-widthUnits * unitScale / 2).toFixed(2);
    const ty = (-5 * unitScale).toFixed(2);

    const svg =
      `<svg xmlns="http://www.w3.org/2000/svg" width="${imgW}" height="${imgH}">` +
      `<g transform="translate(${(imgW / 2).toFixed(1)},${(imgH / 2).toFixed(1)}) rotate(-30) translate(${tx},${ty}) scale(${unitScale.toFixed(3)})">` +
      `<path d="${pathData}" fill="none" stroke="${haloColor}" stroke-width="2.2" stroke-linecap="round" stroke-linejoin="round"/>` +
      `<path d="${pathData}" fill="none" stroke="${fgColor}" stroke-width="1.1" stroke-linecap="round" stroke-linejoin="round"/>` +
      `</g></svg>`;
    return { svgBuffer: Buffer.from(svg), gravity: 'center' };
  }

  // Standard 5 positions: center, southeast, southwest, northeast, northwest
  const allowedGravities = new Set(['center', 'southeast', 'southwest', 'northeast', 'northwest']);
  const gravity = allowedGravities.has(posKey) ? posKey : 'southeast';

  const maxAvailW = Math.max(32, imgW - padX * 2);
  const maxAvailH = Math.max(20, imgH - padY * 2);
  const targetHeightPx = Math.max(12, Math.min(84, baseDim * sizeFactor));
  const unitScale = Math.max(
    0.75,
    Math.min(
      targetHeightPx / 10,
      maxAvailW / Math.max(4, widthUnits),
      maxAvailH / 12
    )
  );

  const textW = Math.ceil(widthUnits * unitScale);
  const textH = Math.ceil(11.5 * unitScale);
  const strokePad = Math.max(4, Math.ceil(unitScale * 2.2));
  const svgW = Math.min(imgW, textW + padX * 2 + strokePad);
  const svgH = Math.min(imgH, textH + padY * 2 + strokePad);

  const offsetX = ((svgW - textW) / 2).toFixed(2);
  const offsetY = ((svgH - 10 * unitScale) / 2).toFixed(2);

  const svg =
    `<svg xmlns="http://www.w3.org/2000/svg" width="${svgW}" height="${svgH}">` +
    `<g transform="translate(${offsetX},${offsetY}) scale(${unitScale.toFixed(3)})">` +
    `<path d="${pathData}" fill="none" stroke="${haloColor}" stroke-width="2.25" stroke-linecap="round" stroke-linejoin="round"/>` +
    `<path d="${pathData}" fill="none" stroke="${fgColor}" stroke-width="1.1" stroke-linecap="round" stroke-linejoin="round"/>` +
    `</g></svg>`;

  return { svgBuffer: Buffer.from(svg), gravity };
}

module.exports = {
  buildWatermarkSvgOverlay,
  measureTextUnits
};
