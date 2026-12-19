'use strict';

const fs = require('fs');
const path = require('path');
const zlib = require('zlib');
const mysql = require('mysql2/promise');

const HASH = 'abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789-_';
const HASH_VALUE = new Map([...HASH].map((char, index) => [char, index]));

const SUBAREA_NAMES = {
  445: 'Incarnam',
};

function decodeSwfBytes(raw) {
  if (raw.length >= 8 && raw.subarray(0, 3).toString('ascii') === 'CWS') {
    return Buffer.concat([raw.subarray(0, 8), zlib.inflateSync(raw.subarray(8))]);
  }
  return raw;
}

function isMapCiphered(mapData) {
  let digits = 0;
  for (let i = 0; i < mapData.length; i++) {
    const code = mapData.charCodeAt(i);
    if (code >= 48 && code <= 57) digits++;
  }
  return digits > 1000;
}

function prepareKey(key) {
  let raw = '';
  for (let i = 0; i + 1 < key.length; i += 2) {
    raw += String.fromCharCode(Number.parseInt(key.slice(i, i + 2), 16));
  }
  try {
    return decodeURIComponent(raw.replace(/\+/g, '%20'));
  } catch (err) {
    return raw;
  }
}

function unescapeJava(str) {
  let out = '';
  for (let i = 0; i < str.length; i++) {
    const ch = str[i];
    if (ch === '\\' && i + 1 < str.length) {
      const next = str[i + 1];
      if (next === 'u' && i + 5 < str.length) {
        const hex = str.slice(i + 2, i + 6);
        if (/^[0-9a-fA-F]{4}$/.test(hex)) {
          out += String.fromCharCode(Number.parseInt(hex, 16));
          i += 5;
          continue;
        }
      }
      if (next === 'n') { out += '\n'; i++; continue; }
      if (next === 't') { out += '\t'; i++; continue; }
      if (next === 'r') { out += '\r'; i++; continue; }
      if (next === 'b') { out += '\b'; i++; continue; }
      if (next === 'f') { out += '\f'; i++; continue; }
      if (next === '\\' || next === '"' || next === "'") { out += next; i++; continue; }
    }
    out += ch;
  }
  return out;
}

function decryptMapData(mapData, key) {
  if (!key) return mapData;
  const prepared = prepareKey(key);
  let sum = 0;
  for (let i = 0; i < prepared.length; i++) sum += prepared.charCodeAt(i) % 16;
  const checksum = Number.parseInt((sum % 16).toString(16), 16) * 2;
  let out = '';
  for (let i = 0; i + 1 < mapData.length; i += 2) {
    const byte = Number.parseInt(mapData.slice(i, i + 2), 16);
    const keyChar = prepared.charCodeAt((Math.floor(i / 2) + checksum) % prepared.length);
    out += String.fromCharCode(byte ^ keyChar);
  }
  return unescapeJava(out);
}

function parseMappos(mappos) {
  const parts = String(mappos || '0,0,0').split(',').map((value) => Number.parseInt(value, 10));
  return {
    x: Number.isFinite(parts[0]) ? parts[0] : 0,
    y: Number.isFinite(parts[1]) ? parts[1] : 0,
    subarea: Number.isFinite(parts[2]) ? parts[2] : 0,
  };
}

function parseSwfMetadata(filePath) {
  const data = decodeSwfBytes(fs.readFileSync(filePath));
  const nbits = data[8] >> 3;
  let pos = 8 + Math.ceil((5 + 4 * nbits) / 8) + 4;
  let body = null;
  while (pos + 2 <= data.length) {
    const hdr = data.readUInt16LE(pos);
    pos += 2;
    const code = hdr >> 6;
    let length = hdr & 0x3f;
    if (length === 0x3f) {
      length = data.readUInt32LE(pos);
      pos += 4;
    }
    if (code === 12) {
      body = data.subarray(pos, pos + length);
      break;
    }
    if (code === 0) break;
    pos += length;
  }
  if (!body || body[0] !== 0x88) return {};
  const count = body.readUInt16LE(3);
  let q = 5;
  const strings = [];
  for (let i = 0; i < count; i++) {
    const end = body.indexOf(0, q);
    if (end === -1) break;
    strings.push(body.subarray(q, end).toString('utf8'));
    q = end + 1;
  }
  const bc = body.subarray(q);
  const stack = [];
  const vars = {};
  let p = 0;

  function readPush(start) {
    const length = bc.readUInt16LE(start);
    let q2 = start + 2;
    const end = q2 + length;
    const values = [];
    while (q2 < end) {
      const type = bc[q2++];
      if (type === 0) {
        const endStr = bc.indexOf(0, q2);
        values.push(bc.subarray(q2, endStr).toString('utf8'));
        q2 = endStr + 1;
      } else if (type === 1) {
        values.push(bc.readFloatLE(q2));
        q2 += 4;
      } else if (type === 2) {
        values.push(null);
      } else if (type === 3) {
        values.push(undefined);
      } else if (type === 4) {
        values.push(bc[q2++]);
      } else if (type === 5) {
        values.push(Boolean(bc[q2++]));
      } else if (type === 6) {
        values.push(bc.readDoubleLE(q2));
        q2 += 8;
      } else if (type === 7) {
        values.push(bc.readInt32LE(q2));
        q2 += 4;
      } else if (type === 8) {
        const idx = bc[q2++];
        values.push(idx < strings.length ? strings[idx] : undefined);
      } else if (type === 9) {
        const idx = bc.readUInt16LE(q2);
        q2 += 2;
        values.push(idx < strings.length ? strings[idx] : undefined);
      } else {
        break;
      }
    }
    return { next: end, values };
  }

  while (p < bc.length) {
    const op = bc[p++];
    if (op === 0) break;
    if (op === 0x96) {
      const pushed = readPush(p);
      p = pushed.next;
      stack.push(...pushed.values);
    } else if (op === 0x1d) {
      const value = stack.pop();
      const name = stack.pop();
      if (typeof name === 'string') vars[name] = value;
    } else if (op === 0x1e) {
      stack.push(stack.length ? stack[stack.length - 1] : undefined);
    } else if (op === 0x17) {
      stack.pop();
    } else if (op === 0x4e) {
      stack.pop();
    } else if (op === 0x4f) {
      stack.pop();
      stack.pop();
      stack.pop();
    } else if (op === 0x3d) {
      const value = stack.pop();
      const name = stack.pop();
      if (typeof name === 'string') vars[name] = value;
    } else if (op === 0x1c) {
      // GetVariable : laisse la pile telle quelle pour notre lecture simplifiée.
    } else if (op === 0x52) {
      // SetTarget
      stack.pop();
    } else if (op === 0x47) {
      const b = stack.pop();
      const a = stack.pop();
      stack.push((Number(a) || 0) + (Number(b) || 0));
    } else if (op === 0x99) {
      p += 2;
    } else if (op === 0x9d) {
      if (p < bc.length) p += 1;
    }
  }
  return vars;
}

class MapService {
  constructor(config) {
    this.config = config;
    this.pool = null;
    this.indexPromise = null;
    this.subareasPromise = null;
    this.previewCache = new Map();
    this.metaCache = new Map();
    this.swfFilesPromise = null;
  }

  getPool() {
    if (!this.pool) {
      this.pool = mysql.createPool({
        host: this.config.db?.host || '127.0.0.1',
        port: this.config.db?.port || 3306,
        user: this.config.db?.user || 'starloco',
        password: this.config.db?.password || '',
        database: this.config.db?.database || 'starloco_game',
        charset: 'utf8mb4',
        waitForConnections: true,
        connectionLimit: 4,
      });
    }
    return this.pool;
  }

  async getIndex() {
    if (!this.indexPromise) {
      this.indexPromise = this.getPool()
        .query('SELECT id, width, heigth, mappos FROM maps ORDER BY id ASC')
        .then(([rows]) => {
          const maps = new Map();
          for (const row of rows) {
            const { x, y, subarea } = parseMappos(row.mappos);
            maps.set(Number(row.id), {
              id: Number(row.id),
              width: Number(row.width),
              height: Number(row.heigth),
              x,
              y,
              subarea,
            });
          }
          return maps;
        })
        .catch((err) => {
          this.indexPromise = null;
          throw err;
        });
    }
    return this.indexPromise;
  }

  async getSubareas() {
    if (!this.subareasPromise) {
      this.subareasPromise = this.getIndex()
        .then((maps) => {
          const groups = new Map();
          for (const map of maps.values()) {
            let group = groups.get(map.subarea);
            if (!group) {
              group = {
                id: map.subarea,
                name: SUBAREA_NAMES[map.subarea] || `Zone #${map.subarea}`,
                count: 0,
                maps: [],
                minX: map.x, maxX: map.x, minY: map.y, maxY: map.y,
              };
              groups.set(map.subarea, group);
            }
            group.count++;
            group.maps.push(map);
            group.minX = Math.min(group.minX, map.x);
            group.maxX = Math.max(group.maxX, map.x);
            group.minY = Math.min(group.minY, map.y);
            group.maxY = Math.max(group.maxY, map.y);
          }
          const list = [...groups.values()];
          list.sort((a, b) => b.count - a.count || a.id - b.id);
          return list;
        })
        .catch((err) => {
          this.subareasPromise = null;
          throw err;
        });
    }
    return this.subareasPromise;
  }

  async getSubareaMaps(subareaId) {
    const subareas = await this.getSubareas();
    const group = subareas.find((s) => s.id === Number(subareaId));
    if (!group) return null;
    return {
      subarea: group.id,
      name: group.name,
      minX: group.minX,
      maxX: group.maxX,
      minY: group.minY,
      maxY: group.maxY,
      count: group.count,
      maps: group.maps.map((m) => ({
        id: m.id,
        x: m.x,
        y: m.y,
        width: m.width,
        height: m.height,
      })),
    };
  }

  async searchMaps(query) {
    const needle = String(query || '').trim();
    if (!needle) return [];
    const maps = await this.getIndex();
    const numeric = /^\d+$/.test(needle);
    const found = [];
    if (numeric) {
      const exact = maps.get(Number.parseInt(needle, 10));
      if (exact) found.push(exact);
    }
    if (/^\d+$/.test(needle)) {
      for (const map of maps.values()) {
        if (found.length >= 50) break;
        if (String(map.id).includes(needle) && !found.some((m) => m.id === map.id)) {
          found.push(map);
        }
      }
    } else {
      const subareas = await this.getSubareas();
      const matching = subareas
        .filter((s) => s.name.toLowerCase().includes(needle.toLowerCase()) || String(s.id) === needle)
        .slice(0, 12);
      for (const group of matching) {
        for (const map of group.maps.slice(0, 30)) found.push(map);
      }
    }
    return found.map((m) => ({
      id: m.id,
      x: m.x,
      y: m.y,
      subarea: m.subarea,
      width: m.width,
      height: m.height,
    }));
  }

  getSwfFileList() {
    if (!this.swfFilesPromise) {
      this.swfFilesPromise = fs.promises
        .readdir(this.config.mapSwfDir || '')
        .then((files) => {
          const map = new Map();
          for (const file of files) {
            const match = /^(\d+)_/.exec(file);
            if (match) {
              const id = Number.parseInt(match[1], 10);
              if (!map.has(id)) map.set(id, file);
            }
          }
          return map;
        })
        .catch(() => new Map());
    }
    return this.swfFilesPromise;
  }

  async getSwfMetadata(id) {
    if (this.metaCache.has(id)) return this.metaCache.get(id);
    const files = await this.getSwfFileList();
    const file = files.get(id);
    if (!file) return {};
    try {
      const meta = parseSwfMetadata(path.join(this.config.mapSwfDir, file));
      const picked = {
        backgroundNum: Number(meta.backgroundNum) || 0,
        ambianceId: Number(meta.ambianceId) || 0,
        musicId: Number(meta.musicId) || 0,
        bOutdoor: Boolean(meta.bOutdoor),
      };
      this.metaCache.set(id, picked);
      return picked;
    } catch (err) {
      console.warn(`[dofus-poto] métadonnées SWF illisibles pour la carte ${id} :`, err.message);
      return {};
    }
  }

  async getMapPreview(id) {
    const mapId = Number.parseInt(id, 10);
    if (!Number.isInteger(mapId) || mapId <= 0) return null;
    if (this.previewCache.has(mapId)) return this.previewCache.get(mapId);

    const index = await this.getIndex();
    const info = index.get(mapId);
    if (!info) return null;

    const [rows] = await this.getPool().query(
      'SELECT width, heigth, mapData, `key` FROM maps WHERE id = ? LIMIT 1',
      [mapId],
    );
    if (!rows.length) return null;
    const row = rows[0];
    const width = Number(row.width) || info.width;
    const height = Number(row.heigth) || info.height;
    let mapData = String(row.mapData || '');
    if (isMapCiphered(mapData)) {
      try {
        mapData = decryptMapData(mapData, row.key);
      } catch (err) {
        mapData = '';
      }
    }

    const meta = await this.getSwfMetadata(mapId);
    const expectedCells = width * height + (width - 1) * (height - 1);
    const cells = [];
    if (mapData.length === expectedCells * 10 && [...mapData].every((c) => HASH_VALUE.has(c))) {
      const values = new Uint8Array(mapData.length);
      for (let i = 0; i < mapData.length; i++) values[i] = HASH_VALUE.get(mapData[i]);
      for (let cell = 0; cell < expectedCells; cell++) {
        const b = values.subarray(cell * 10, cell * 10 + 10);
        const ground = ((b[0] & 0x18) << 6) | ((b[2] & 0x07) << 6) | (b[3] & 0x3f);
        const rot = (b[1] & 0x30) >> 4;
        const flip = (b[4] & 0x02) >> 1;
        const level = b[1] & 0x0f;
        cells.push(ground, rot, flip, level);
      }
    }

    const payload = {
      id: mapId,
      width,
      height,
      x: info.x,
      y: info.y,
      subarea: info.subarea,
      subareaName: SUBAREA_NAMES[info.subarea] || `Zone #${info.subarea}`,
      backgroundNum: meta.backgroundNum || 0,
      cells,
    };
    this.previewCache.set(mapId, payload);
    if (this.previewCache.size > 300) {
      const firstKey = this.previewCache.keys().next().value;
      this.previewCache.delete(firstKey);
    }
    return payload;
  }
}

module.exports = {
  MapService,
  decryptMapData,
  isMapCiphered,
  parseMappos,
  parseSwfMetadata,
  HASH,
};
