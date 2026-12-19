'use strict';

const fs = require('fs');
const path = require('path');
const zlib = require('zlib');
const { parseLevel } = require('./spells');

let baselineCache = null;

function loadBaseline() {
  if (!baselineCache) {
    const gzPath = path.join(__dirname, 'spell-baseline.json.gz');
    baselineCache = JSON.parse(zlib.gunzipSync(fs.readFileSync(gzPath)).toString('utf8'));
  }
  return baselineCache;
}

// ----------------------------------------------------------------------
// Encodage AVM1 minimal (SWF ActionScript 1/2) pour réécrire les sorts
// dans le SWF de langue du client Dofus Retro.
// ----------------------------------------------------------------------

class ByteWriter {
  constructor() {
    this.parts = [];
  }

  bytes(buffer) {
    this.parts.push(buffer);
  }

  u8(value) {
    this.parts.push(Buffer.from([value & 0xff]));
  }

  u16(value) {
    const b = Buffer.alloc(2);
    b.writeUInt16LE(value & 0xffff, 0);
    this.parts.push(b);
  }

  u32(value) {
    const b = Buffer.alloc(4);
    b.writeUInt32LE(value >>> 0, 0);
    this.parts.push(b);
  }

  simple(code) {
    this.u8(code);
  }

  action(code, payload) {
    this.u8(code);
    this.u16(payload.length);
    this.bytes(payload);
  }

  toBuffer() {
    return Buffer.concat(this.parts);
  }
}

function pushValue(writer, value) {
  let payload;
  if (value === null) {
    payload = Buffer.from([0x02]);
  } else if (value === undefined) {
    payload = Buffer.from([0x03]);
  } else if (typeof value === 'boolean') {
    payload = Buffer.from([0x05, value ? 1 : 0]);
  } else if (typeof value === 'number') {
    if (Number.isInteger(value) && value >= -2147483648 && value <= 2147483647) {
      payload = Buffer.alloc(5);
      payload[0] = 0x07;
      payload.writeInt32LE(value, 1);
    } else {
      payload = Buffer.alloc(9);
      payload[0] = 0x06;
      payload.writeDoubleLE(value, 1);
    }
  } else if (typeof value === 'string') {
    const text = Buffer.from(value, 'utf8');
    payload = Buffer.concat([Buffer.from([0x00]), text, Buffer.from([0x00])]);
  } else {
    throw new Error(`Valeur AVM1 non gérée : ${typeof value}`);
  }
  writer.action(0x96, payload);
}

function emitValue(writer, value) {
  if (Array.isArray(value)) {
    for (let i = value.length - 1; i >= 0; i -= 1) {
      emitValue(writer, value[i]);
    }
    pushValue(writer, value.length);
    writer.simple(0x42); // InitArray
    return;
  }
  if (value !== null && typeof value === 'object') {
    const entries = Object.entries(value);
    for (const [key, item] of entries) {
      pushValue(writer, key);
      emitValue(writer, item);
    }
    pushValue(writer, entries.length);
    writer.simple(0x43); // InitObject
    return;
  }
  pushValue(writer, value);
}

// ----------------------------------------------------------------------
// Conversion des données de la table `sorts` vers le format du SWF client
// ----------------------------------------------------------------------

function toClientArg(value) {
  const raw = String(value ?? '').trim();
  if (raw === '-1' || raw === '') return null;
  return /^-?\d+$/.test(raw) ? Number(raw) : raw;
}

function effectsToClient(raw, isCritical) {
  const value = String(raw ?? '').trim();
  if (!value || value === '-1') return isCritical ? null : [];
  const out = [];
  for (const segment of value.split('|')) {
    const text = segment.trim();
    if (!text) continue;
    const tokens = text.split(';').map((token) => token.trim());
    const effect = [
      Number(tokens[0]),
      toClientArg(tokens[1]),
      toClientArg(tokens[2]),
      toClientArg(tokens[3]),
      tokens[4] === '' || tokens[4] === undefined ? 0 : Number(tokens[4]),
      tokens[5] === '' || tokens[5] === undefined ? 0 : Number(tokens[5]),
      '',
    ];
    if (tokens[6] !== undefined) effect.push(tokens[6]);
    out.push(effect);
  }
  return out;
}

function parseStateList(value) {
  return String(value ?? '')
    .split(',')
    .map((part) => part.trim())
    .filter(Boolean)
    .map(Number)
    .filter((n) => Number.isFinite(n));
}

function parseHiddenStates(raw) {
  const values = String(raw ?? '')
    .split(';')
    .map((part) => part.trim())
    .filter(Boolean)
    .map(Number)
    .filter((n) => Number.isFinite(n));
  if (!values.length) return values;
  const defaults = new Set([1, 3, 18, 19, 41]);
  if (!defaults.has(values[0])) {
    return [values[0], ...values.slice(1).sort((a, b) => a - b)];
  }
  return [...values].sort((a, b) => a - b);
}

function buildClientSpell(row, meta) {
  const spell = {
    n: row.nom,
    d: meta.d,
    i: meta.i,
    p: meta.p,
    g: meta.g,
    b: meta.b,
    t: meta.t,
    o: meta.o,
    c: meta.c,
  };

  for (let level = 1; level <= 6; level += 1) {
    const raw = String(row[`lvl${level}`] ?? '').trim();
    if (!raw || raw === '-1') continue;
    const parsed = parseLevel(raw);
    if (parsed.kind !== 'structured') return null;
    const parts = parsed.raw.split(',').map((part) => part.trim());
    if (parts.length !== 20) return null;
    const uniqueId = meta.u?.[`l${level}`] ?? 1_000_000 + row.id * 10 + level;
    spell[`l${level}`] = [
      effectsToClient(parts[0], false),
      effectsToClient(parts[1], true),
      Number(parts[2]),
      Number(parts[3]),
      Number(parts[4]),
      Number(parts[5]),
      Number(parts[6]),
      parts[7] === 'true',
      parts[8] === 'true',
      parts[9] === 'true',
      parts[10] === 'true',
      Number(parts[11]),
      Number(parts[12]),
      Number(parts[13]),
      Number(parts[14]),
      parts[15],
      parseStateList(row.needed_state),
      parseHiddenStates(parts[17]),
      Number(parts[18]),
      parts[19] === 'true',
      uniqueId,
    ];
  }
  if (!spell.l1) return null;
  return spell;
}

function buildOverrideScript(rows, version) {
  const writer = new ByteWriter();
  const baseline = loadBaseline();
  let count = 0;

  for (const row of rows) {
    const meta = baseline[String(row.id)];
    if (!meta) continue;
    const spell = buildClientSpell(row, meta);
    if (!spell) continue;
    pushValue(writer, 'S');
    writer.simple(0x1c); // GetVariable
    pushValue(writer, Number(row.id));
    emitValue(writer, spell);
    writer.simple(0x4f); // SetMember
    count += 1;
  }

  // Met à jour VERSION avec le numéro servi (pour les fichiers mis en cache).
  pushValue(writer, 'VERSION');
  pushValue(writer, Number(version) || 1162);
  writer.simple(0x1d); // SetVariable
  return { script: writer.toBuffer(), count };
}

// ----------------------------------------------------------------------
// Lecture / réécriture du conteneur SWF
// ----------------------------------------------------------------------

function parseSwfTemplate(buffer) {
  const signature = buffer.slice(0, 3).toString('latin1');
  const version = buffer[3];
  let body;
  if (signature === 'CWS') {
    body = zlib.inflateSync(buffer.slice(8));
  } else if (signature === 'FWS') {
    body = Buffer.from(buffer.slice(8));
  } else {
    throw new Error(`Format SWF non supporté : ${signature}`);
  }

  const nbits = body[0] >> 3;
  const rectBytes = Math.ceil((5 + 4 * nbits) / 8);
  let offset = rectBytes + 4; // RECT + frame rate (2) + frame count (2)
  const header = body.slice(0, offset);
  const tags = [];
  while (offset + 2 <= body.length) {
    const codeLength = body.readUInt16LE(offset);
    offset += 2;
    const code = codeLength >> 6;
    let length = codeLength & 0x3f;
    if (length === 0x3f) {
      length = body.readUInt32LE(offset);
      offset += 4;
    }
    const data = body.slice(offset, offset + length);
    offset += length;
    tags.push({ code, data });
    if (code === 0) break;
  }
  return { version, header, tags };
}

function encodeTag(code, data) {
  const parts = [];
  if (data.length < 0x3f) {
    const head = Buffer.alloc(2);
    head.writeUInt16LE((code << 6) | data.length, 0);
    parts.push(head);
  } else {
    const head = Buffer.alloc(6);
    head.writeUInt16LE((code << 6) | 0x3f, 0);
    head.writeUInt32LE(data.length, 2);
    parts.push(head);
  }
  parts.push(data);
  return Buffer.concat(parts);
}

function patchSwf(templateBuffer, overrideScript, swfVersion) {
  const parsed = parseSwfTemplate(templateBuffer);
  const tags = parsed.tags.map((tag) => ({ ...tag }));
  let insertAt = tags.findIndex((tag) => tag.code === 1);
  if (insertAt === -1) insertAt = tags.findIndex((tag) => tag.code === 0);
  if (insertAt === -1) insertAt = tags.length;

  tags.splice(insertAt, 0, { code: 12, data: overrideScript });

  const bodyParts = [parsed.header];
  for (const tag of tags) {
    bodyParts.push(encodeTag(tag.code, tag.data));
  }
  const body = Buffer.concat(bodyParts);
  const compressed = zlib.deflateSync(body, { level: 9 });
  const header = Buffer.alloc(8);
  header.write('CWS', 0, 'latin1');
  header[3] = parsed.version;
  header.writeUInt32LE(body.length + 8, 4);
  return Buffer.concat([header, compressed]);
}

function buildPatchedSpellSwf(rows, templatePath, version = 1162) {
  const template = fs.readFileSync(templatePath);
  const { script, count } = buildOverrideScript(rows, version);
  return { swf: patchSwf(template, script, version), count };
}

module.exports = {
  loadBaseline,
  buildClientSpell,
  buildOverrideScript,
  patchSwf,
  parseSwfTemplate,
  buildPatchedSpellSwf,
};
