'use strict';

const fs = require('fs');
const path = require('path');
const { execFile } = require('child_process');
const { promisify } = require('util');

const execFileAsync = promisify(execFile);

const MANIFEST_PATH = path.join(__dirname, '..', 'app-ui', 'tools-manifest.json');

const TOOL_ENV_MAP = {
  ffmpeg: 'AYUSHSERVER_BIN_FFMPEG',
  ffprobe: 'AYUSHSERVER_BIN_FFPROBE',
  qpdf: 'AYUSHSERVER_BIN_QPDF',
  gs: 'AYUSHSERVER_BIN_GS',
  pdftoppm: 'AYUSHSERVER_BIN_PDFTOPPM',
  pdfinfo: 'AYUSHSERVER_BIN_PDFINFO'
};

const TOOL_ANDROID_SO_MAP = {
  ffmpeg: 'libayush_ffmpeg.so',
  ffprobe: 'libayush_ffprobe.so',
  qpdf: 'libayush_qpdf.so',
  gs: 'libayush_gs.so',
  pdftoppm: 'libayush_pdftoppm.so',
  pdfinfo: 'libayush_pdfinfo.so'
};

function loadDynamicToolsManifest() {
  try {
    if (!fs.existsSync(MANIFEST_PATH)) return [];
    const parsed = JSON.parse(fs.readFileSync(MANIFEST_PATH, 'utf8'));
    return Array.isArray(parsed?.tools) ? parsed.tools : [];
  } catch (_) {
    return [];
  }
}

function getDynamicToolMaps() {
  const envMap = { ...TOOL_ENV_MAP };
  const soMap = { ...TOOL_ANDROID_SO_MAP };
  for (const tool of loadDynamicToolsManifest()) {
    for (const bin of tool.binaries || []) {
      const key = String(bin?.name || '').trim().toLowerCase();
      if (!key) continue;
      if (bin.envVar) envMap[key] = String(bin.envVar).trim();
      if (bin.bundledSo) soMap[key] = String(bin.bundledSo).trim();
    }
  }
  return { envMap, soMap };
}

function classifyToolType(binSpec, toolSpec) {
  const nativeDir = process.env.AYUSHSERVER_NATIVE_BIN_DIR;
  if (nativeDir) {
    const soName = String(binSpec?.bundledSo || '').trim();
    if (soName && isExecutableFile(path.join(nativeDir, soName))) {
      return 'system';
    }
    return 'user';
  }
  return toolSpec && (toolSpec.required || toolSpec.includeInFullApk) ? 'system' : 'user';
}

/**
 * Checks if a candidate file exists and is executable.
 * @param {string} filePath
 * @returns {boolean}
 */
function isExecutableFile(filePath) {
  if (!filePath || typeof filePath !== 'string') return false;
  try {
    const stat = fs.statSync(filePath);
    if (!stat.isFile()) return false;
    fs.accessSync(filePath, fs.constants.X_OK);
    return true;
  } catch (_) {
    return false;
  }
}

/**
 * Resolves the absolute path to a native tool binary.
 * Checks explicit env override (AYUSHSERVER_BIN_*), then AYUSHSERVER_NATIVE_BIN_DIR,
 * then standard PATH lookup. Returns null if not found.
 * @param {string} toolName
 * @returns {string|null}
 */
function findExecutable(toolName) {
  const key = String(toolName || '').trim().toLowerCase();
  if (!key) return null;

  const { envMap, soMap } = getDynamicToolMaps();

  // 1. Explicit per-tool env override (used by Android APK nativeLibraryDir)
  const envVar = envMap[key];
  if (envVar && process.env[envVar]) {
    const overridePath = path.resolve(process.env[envVar]);
    if (isExecutableFile(overridePath)) {
      return overridePath;
    }
  }

  // 2. Native library dir convention (libayush_<tool>.so)
  if (process.env.AYUSHSERVER_NATIVE_BIN_DIR && soMap[key]) {
    const soPath = path.join(process.env.AYUSHSERVER_NATIVE_BIN_DIR, soMap[key]);
    if (isExecutableFile(soPath)) {
      return soPath;
    }
  }

  // 3. Standard PATH search (Termux / Linux)
  const dirs = String(process.env.PATH || '').split(path.delimiter).filter(Boolean);
  for (const dir of dirs) {
    const candidate = path.join(dir, toolName);
    if (isExecutableFile(candidate)) {
      return candidate;
    }
  }

  return null;
}

/**
 * Resolves the executable path to pass to spawn/execFile, falling back to toolName.
 * @param {string} toolName
 * @returns {string}
 */
function resolveToolExecutable(toolName) {
  return findExecutable(toolName) || toolName;
}

/**
 * Probes a CLI binary by running its version flag without shell interpolation.
 * @param {string} toolName
 * @param {string} versionArg
 * @param {RegExp} regex
 * @param {{ parseStderr?: boolean }} [options]
 */
async function probeCliTool(toolName, versionArg = '-version', regex = /version\s+([^\s,]+)/i, options = {}) {
  const resolved = findExecutable(toolName);
  if (!resolved) {
    return {
      installed: false,
      available: false,
      version: null,
      path: null,
      error: `${toolName} binary not found`
    };
  }

  try {
    const { stdout, stderr } = await execFileAsync(resolved, [versionArg], {
      timeout: 4000,
      maxBuffer: 512 * 1024
    });
    const raw = options.parseStderr
      ? `${stderr || ''}\n${stdout || ''}`
      : `${stdout || ''}\n${stderr || ''}`;
    const firstLine = raw.trim().split('\n')[0]?.trim() || '';
    const match = firstLine.match(regex) || raw.match(regex);
    return {
      installed: true,
      available: true,
      version: match ? match[1] : (firstLine || 'installed'),
      details: firstLine,
      path: resolved
    };
  } catch (err) {
    return {
      installed: false,
      available: false,
      version: null,
      path: resolved,
      error: err.message
    };
  }
}

/**
 * Probes Node.js built-in node:sqlite capability.
 */
function probeSqliteCapability() {
  try {
    const { DatabaseSync } = require('node:sqlite');
    const memDb = new DatabaseSync(':memory:');
    const row = memDb.prepare('SELECT sqlite_version() AS ver').get();
    memDb.close();
    return {
      available: true,
      installed: true,
      engine: 'node:sqlite (DatabaseSync)',
      version: row?.ver || 'unknown'
    };
  } catch (err) {
    return {
      available: false,
      installed: false,
      engine: 'node:sqlite',
      version: null,
      error: err.message
    };
  }
}

/**
 * Probes Sharp and @img/sharp-wasm32 availability.
 */
function probeSharpCapabilities() {
  let sharpInfo = {
    available: false,
    installed: false,
    version: null,
    libvipsVersion: null,
    isWasm: false,
    error: null
  };
  let sharpWasmInfo = {
    available: false,
    installed: false,
    version: null,
    libvipsVersion: null,
    error: null
  };

  try {
    const sharp = require('sharp');
    const versions = sharp.versions || {};
    sharpInfo = {
      available: true,
      installed: true,
      version: versions.sharp || null,
      libvipsVersion: versions.vips || null,
      isWasm: Boolean(versions.emscripten),
      emscriptenVersion: versions.emscripten || null,
      versions
    };
  } catch (err) {
    sharpInfo.error = err.message;
  }

  try {
    const sharpWasmPkg = require('@img/sharp-wasm32/package');
    let wasmVersions = null;
    try {
      wasmVersions = require('@img/sharp-wasm32/versions');
    } catch (_) {}
    sharpWasmInfo = {
      available: Boolean(sharpInfo.available && sharpInfo.isWasm),
      installed: true,
      version: sharpWasmPkg.version || null,
      libvipsVersion: wasmVersions?.vips || sharpInfo.libvipsVersion || null
    };
  } catch (err) {
    sharpWasmInfo.error = err.message;
  }

  return { sharp: sharpInfo, sharpWasm: sharpWasmInfo };
}

/**
 * Collects live availability for all runtime engines and native CLI tools.
 */
async function getSystemCapabilitiesAsync() {
  const [ffmpeg, ffprobe, qpdf, ghostscript, pdftoppm, pdfinfo] = await Promise.all([
    probeCliTool('ffmpeg', '-version', /ffmpeg version\s+([^\s]+)/i),
    probeCliTool('ffprobe', '-version', /ffprobe version\s+([^\s]+)/i),
    probeCliTool('qpdf', '--version', /qpdf version\s+([^\s]+)/i),
    probeCliTool('gs', '--version', /^([0-9.]+)/i),
    probeCliTool('pdftoppm', '-v', /pdftoppm version\s+([^\s]+)/i, { parseStderr: true }),
    probeCliTool('pdfinfo', '-v', /pdfinfo version\s+([^\s]+)/i, { parseStderr: true })
  ]);

  const sqlite = probeSqliteCapability();
  const { sharp, sharpWasm } = probeSharpCapabilities();
  const popplerAvailable = Boolean(pdftoppm.available || pdfinfo.available);

  const nodejsInfo = {
    available: true,
    installed: true,
    version: process.version,
    platform: process.platform,
    arch: process.arch,
    toolType: 'system'
  };

  const coreProbedMap = {
    node: nodejsInfo,
    ffmpeg,
    ffprobe,
    qpdf,
    gs: ghostscript,
    pdftoppm,
    pdfinfo
  };

  const manifestTools = loadDynamicToolsManifest();
  const extraProbes = [];
  for (const tool of manifestTools) {
    for (const bin of tool.binaries || []) {
      const binName = String(bin?.name || '').trim();
      const key = binName.toLowerCase();
      if (!binName || coreProbedMap[key]) continue;
      extraProbes.push(
        (async () => {
          const arg = String(bin?.smokeArg || '').trim() || '--version';
          const probed = await probeCliTool(binName, arg, /(?:version\s+|jq-)([^\s,]+)|([0-9]+\.[0-9]+(?:\.[0-9]+)?)/i);
          return { key, probed };
        })()
      );
    }
  }
  const extraResults = await Promise.all(extraProbes);
  for (const item of extraResults) {
    coreProbedMap[item.key] = item.probed;
  }

  const dynamicTools = [];
  for (const tool of manifestTools) {
    for (const bin of tool.binaries || []) {
      const binName = String(bin?.name || '').trim();
      const key = binName.toLowerCase();
      if (!binName) continue;
      const probed = coreProbedMap[key] || { available: false, installed: false, version: null, path: null };
      const toolType = classifyToolType(bin, tool);
      if (probed && typeof probed === 'object') {
        probed.toolType = toolType;
      }
      dynamicTools.push({
        id: binName,
        packageName: tool.packageName || binName,
        label: bin.shortName || tool.displayName || binName,
        toolType,
        available: Boolean(probed.available),
        installed: Boolean(probed.installed),
        version: probed.version || null,
        path: probed.path || null,
        error: probed.error || null
      });
    }
  }

  return {
    nodejs: nodejsInfo,
    sqlite: { ...sqlite, toolType: 'system' },
    ffmpeg: { ...ffmpeg, toolType: ffmpeg.toolType || 'system' },
    ffprobe: { ...ffprobe, toolType: ffprobe.toolType || 'system' },
    qpdf: { ...qpdf, toolType: qpdf.toolType || 'system' },
    ghostscript: { ...ghostscript, toolType: ghostscript.toolType || 'system' },
    poppler: {
      available: popplerAvailable,
      installed: popplerAvailable,
      version: pdftoppm.version || pdfinfo.version || null,
      pdftoppm: pdftoppm.available,
      pdfinfo: pdfinfo.available,
      toolType: (pdftoppm.toolType === 'user' || pdfinfo.toolType === 'user') ? 'user' : 'system'
    },
    pdftoppm: { ...pdftoppm, toolType: pdftoppm.toolType || 'system' },
    pdfinfo: { ...pdfinfo, toolType: pdfinfo.toolType || 'system' },
    sharp: { ...sharp, toolType: 'system' },
    sharpWasm: { ...sharpWasm, toolType: 'system' },
    dynamicTools
  };
}

module.exports = {
  findExecutable,
  resolveToolExecutable,
  isExecutableFile,
  probeCliTool,
  probeSqliteCapability,
  probeSharpCapabilities,
  getSystemCapabilitiesAsync
};
