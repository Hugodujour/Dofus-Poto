'use strict';

const fs = require('fs');
const path = require('path');
const { ValidationError } = require('./domain');
const { EFFECT_NAMES, effectName } = require('./effect-names');

const CLASSES = [
  { key: 'feca', name: 'Féca', color: '#b6443c', first: 1, last: 20 },
  { key: 'osamodas', name: 'Osamodas', color: '#7c8f3f', first: 21, last: 40 },
  { key: 'enutrof', name: 'Enutrof', color: '#a67c24', first: 41, last: 60 },
  { key: 'sram', name: 'Sram', color: '#7b3f8f', first: 61, last: 80 },
  { key: 'xelor', name: 'Xelor', color: '#2f6fa8', first: 81, last: 100 },
  { key: 'ecaflip', name: 'Ecaflip', color: '#c0632a', first: 101, last: 120 },
  { key: 'eniripsa', name: 'Eniripsa', color: '#1f8f7a', first: 121, last: 140 },
  { key: 'iop', name: 'Iop', color: '#a4452f', first: 141, last: 160 },
  { key: 'cra', name: 'Cra', color: '#4e7d32', first: 161, last: 180 },
  { key: 'sadida', name: 'Sadida', color: '#3d7a52', first: 181, last: 200 },
  { key: 'sacrieur', name: 'Sacrieur', color: '#8f2f3f', first: 431, last: 450 },
  { key: 'pandawa', name: 'Pandawa', color: '#b5821e', first: 686, last: 705 },
];

const COMMON_GROUP = { key: 'common', name: 'Communs', color: '#64748b' };
const OTHER_GROUP = { key: 'autres', name: 'Autres sorts', color: '#64748b' };

const ICONS_DIR = path.join(__dirname, '..', 'public', 'img', 'spells');
let iconIdsCache = null;

function iconIds() {
  if (!iconIdsCache) {
    iconIdsCache = new Set();
    try {
      for (const file of fs.readdirSync(ICONS_DIR)) {
        if (/^\d+\.png$/.test(file)) iconIdsCache.add(Number.parseInt(file, 10));
      }
    } catch (err) {
      // Dossier absent : toutes les icônes retombent sur le visuel par défaut.
    }
  }
  return iconIdsCache;
}

function spellIconUrl(id) {
  const numericId = Number(id);
  return iconIds().has(numericId)
    ? `/static/img/spells/${numericId}.png`
    : '/static/img/spells/default.png';
}

function classInfoForId(id) {
  const numericId = Number(id);
  if (numericId === 0) return COMMON_GROUP;
  for (const cls of CLASSES) {
    if (numericId >= cls.first && numericId <= cls.last) return cls;
  }
  return OTHER_GROUP;
}

function classByKey(key) {
  if (key === 'common') return COMMON_GROUP;
  if (key === 'autres') return OTHER_GROUP;
  return CLASSES.find((cls) => cls.key === key) || null;
}

function normalizeText(value) {
  return String(value ?? '')
    .normalize('NFD')
    .replace(/[\u0300-\u036f]/g, '')
    .toLowerCase();
}

function filterSpells(spells, { q = '', classKey = 'all' } = {}) {
  const needle = normalizeText(q).trim();
  const queryId = /^\d+$/.test(needle) ? Number(needle) : null;
  return spells.filter((spell) => {
    if (classKey && classKey !== 'all') {
      const info = classInfoForId(spell.id);
      if (info.key !== classKey) return false;
    }
    if (!needle) return true;
    if (queryId !== null && spell.id === queryId) return true;
    return normalizeText(spell.nom).includes(needle);
  });
}

function groupSpells(spells, { openOthers = false } = {}) {
  const groups = [
    ...CLASSES.map((cls) => ({ ...cls, spells: [], open: true })),
    { ...COMMON_GROUP, spells: [], open: true },
    { ...OTHER_GROUP, spells: [], open: Boolean(openOthers) },
  ];
  const byKey = new Map(groups.map((group) => [group.key, group]));
  for (const spell of spells) {
    const info = classInfoForId(spell.id);
    const group = byKey.get(info.key);
    if (!group) continue;
    group.spells.push({
      ...spell,
      icon: spellIconUrl(spell.id),
    });
  }
  return groups.filter((group) => group.spells.length > 0);
}

function buildTabCounts(spells) {
  const counts = {
    all: spells.length,
    common: 0,
    autres: 0,
  };
  for (const cls of CLASSES) counts[cls.key] = 0;
  for (const spell of spells) {
    const info = classInfoForId(spell.id);
    counts[info.key] = (counts[info.key] || 0) + 1;
  }
  return counts;
}

function formFromSpell(spell) {
  return {
    nom: spell.nom,
    sprite: spell.sprite,
    spriteInfos: spell.spriteInfos,
    lvl1: spell.lvl1,
    lvl2: spell.lvl2,
    lvl3: spell.lvl3,
    lvl4: spell.lvl4,
    lvl5: spell.lvl5,
    lvl6: spell.lvl6,
    effectTarget: spell.effectTarget,
    type: spell.type,
    duration: spell.duration,
    invalid_state: spell.invalid_state,
    needed_state: spell.needed_state,
  };
}

function formFromBody(body) {
  const text = (key) => String(body[key] ?? '');
  return {
    nom: text('nom'),
    sprite: text('sprite'),
    spriteInfos: text('spriteInfos'),
    lvl1: text('lvl1'),
    lvl2: text('lvl2'),
    lvl3: text('lvl3'),
    lvl4: text('lvl4'),
    lvl5: text('lvl5'),
    lvl6: text('lvl6'),
    effectTarget: text('effectTarget'),
    type: text('type'),
    duration: text('duration'),
    invalid_state: text('invalid_state'),
    needed_state: text('needed_state'),
  };
}

function requireInt(value, label, min, max) {
  const raw = String(value ?? '').trim();
  if (!/^-?\d+$/.test(raw)) {
    throw new ValidationError(`${label} : nombre entier attendu.`);
  }
  const parsed = Number.parseInt(raw, 10);
  if (parsed < min || parsed > max) {
    throw new ValidationError(`${label} : doit être compris entre ${min} et ${max}.`);
  }
  return parsed;
}

function requireLength(value, label, maxLength) {
  if (value.length > maxLength) {
    throw new ValidationError(`${label} : ${maxLength} caractères maximum.`);
  }
}

// ----------------------------------------------------------------------
// Lecture / écriture des niveaux de sort
// Format d'un niveau : 20 champs séparés par des virgules.
// 0 effets, 1 effets CC, 2 coût PA, 3 portée min, 4 portée max, 5 taux CC,
// 6 taux EC, 7 ligne, 8 ligne de vue, 9 cellule vide, 10 modifie PO,
// 11 technique (0), 12 max/tour, 13 max/cible, 14 rechargement, 15 type de
// portée, 16 technique (-1), 17 technique (états), 18 niveau requis, 19 EC fin de tour.
// ----------------------------------------------------------------------

function parseEffectChain(raw) {
  const value = String(raw ?? '').trim();
  if (!value || value === '-1') return [];
  const effects = [];
  for (const segment of value.split('|')) {
    const trimmed = segment.trim();
    if (!trimmed) continue;
    const parts = trimmed.split(';').map((part) => part.trim());
    const id = parts[0];
    const args = parts.slice(1);
    if (!/^-?\d+$/.test(id)) return null;
    if (args.length < 5 || args.length > 6) return null;
    if (args.some((arg) => /[|,]/.test(arg))) return null;
    effects.push({
      id,
      name: effectName(id),
      v1: args[0],
      v2: args[1],
      v3: args[2],
      turns: args[3],
      chance: args[4],
      jet: args[5] ?? '',
    });
  }
  return effects;
}

function parseLevel(raw) {
  const value = String(raw ?? '').trim();
  if (value === '-1' || value === '') return { kind: 'absent', raw: value || '-1' };

  const parts = value.split(',').map((part) => part.trim());
  if (parts.length !== 20) return { kind: 'raw', raw: value };
  if (parts[0] === '' || parts[1] === '') return { kind: 'raw', raw: value };

  const effects = parseEffectChain(parts[0]);
  const ccEffects = parseEffectChain(parts[1]);
  if (!effects || !ccEffects) return { kind: 'raw', raw: value };

  const boolIndexes = [7, 8, 9, 10, 19];
  if (boolIndexes.some((index) => parts[index] !== 'true' && parts[index] !== 'false')) {
    return { kind: 'raw', raw: value };
  }
  const numberIndexes = [2, 3, 4, 5, 6, 12, 13, 14, 18];
  if (numberIndexes.some((index) => !/^-?\d+$/.test(parts[index]))) {
    return { kind: 'raw', raw: value };
  }
  if (!/^[A-Za-z0-9_\-\s]*$/.test(parts[15])) return { kind: 'raw', raw: value };

  return {
    kind: 'structured',
    raw: value,
    effects,
    ccEffects,
    pa: parts[2],
    poMin: parts[3],
    poMax: parts[4],
    ccRate: parts[5],
    ecRate: parts[6],
    line: parts[7] === 'true',
    los: parts[8] === 'true',
    emptyCell: parts[9] === 'true',
    modifPO: parts[10] === 'true',
    hidden11: parts[11],
    maxByTurn: parts[12],
    maxByTarget: parts[13],
    cooldown: parts[14],
    rangeType: parts[15],
    hidden16: parts[16],
    hidden17: parts[17],
    requiredLevel: parts[18],
    ecEndTurn: parts[19] === 'true',
  };
}

function levelSummary(data) {
  if (!data) return '';
  const range = String(data.poMin) === String(data.poMax)
    ? `${data.poMin} case(s)`
    : `de ${data.poMin} à ${data.poMax} cases`;
  let text = `${data.pa} PA · Portée ${range} · ${data.ccRate} % CC · ${data.ecRate} % EC · Niveau requis ${data.requiredLevel}`;
  if (Number(data.cooldown) > 0) text += ` · Rechargement ${data.cooldown} tour(s)`;
  return text;
}

function makeLevelView(level, parsed) {
  if (parsed.kind === 'absent') {
    return {
      level,
      present: false,
      mode: 'absent',
      onMode: 'structured',
      rawText: '-1',
      data: null,
      summary: '',
    };
  }
  if (parsed.kind === 'raw') {
    return {
      level,
      present: true,
      mode: 'raw',
      onMode: 'raw',
      rawText: parsed.raw,
      data: null,
      summary: '',
    };
  }
  return {
    level,
    present: true,
    mode: 'structured',
    onMode: 'structured',
    rawText: parsed.raw,
    data: parsed,
    summary: levelSummary(parsed),
  };
}

function levelsFromSpell(spell) {
  const levels = [];
  for (let level = 1; level <= 6; level += 1) {
    levels.push(makeLevelView(level, parseLevel(spell[`lvl${level}`])));
  }
  return levels;
}

function asArray(value) {
  if (Array.isArray(value)) return value;
  if (value === undefined || value === null) return [];
  return [value];
}

function truthyValue(value) {
  return value === true || value === 1 || value === '1' || value === 'true' || value === 'on';
}

function collectEffectRows(body, prefix) {
  const ids = asArray(body[`${prefix}_id`]);
  const fields = ['v1', 'v2', 'v3', 'turns', 'chance', 'jet'];
  const arrays = {};
  for (const field of fields) arrays[field] = asArray(body[`${prefix}_${field}`]);
  const rows = [];
  for (let index = 0; index < ids.length; index += 1) {
    const row = {
      id: String(ids[index] ?? '').trim(),
      name: '',
    };
    for (const field of fields) row[field] = String(arrays[field][index] ?? '').trim();
    row.name = effectName(row.id);
    if (Object.values(row).every((value) => value === '' || value === row.name)) continue;
    if (!row.id && fields.every((field) => row[field] === '')) continue;
    rows.push(row);
  }
  return rows;
}

function effectsRawFromBody(body, prefix, level, label) {
  const rows = collectEffectRows(body, prefix);
  if (rows.length === 0) return '-1';
  const effects = [];
  for (const row of rows) {
    if (!/^-?\d+$/.test(row.id)) {
      throw new ValidationError(`Niveau ${level} — ${label} : type d'effet invalide.`);
    }
    for (const field of ['v1', 'v2', 'v3', 'turns']) {
      if (!/^-?\d+$/.test(row[field])) {
        throw new ValidationError(
          `Niveau ${level} — ${label} : les valeurs et la durée de l'effet « ${effectName(row.id)} » doivent être des nombres entiers.`,
        );
      }
    }
    for (const field of ['chance', 'jet']) {
      requireLength(row[field], `Niveau ${level} — ${label}`, 60);
      if (/[|,]/.test(row[field])) {
        throw new ValidationError(`Niveau ${level} — ${label} : caractères interdits dans un effet.`);
      }
    }
    if (row.jet && !/^[0-9dD+\-* ]+$/.test(row.jet)) {
      throw new ValidationError(
        `Niveau ${level} — ${label} : jet invalide « ${row.jet} » (exemple attendu : 1d5+1).`,
      );
    }
    const parts = [row.id, row.v1, row.v2, row.v3, row.turns, row.chance];
    if (row.jet !== '') parts.push(row.jet);
    effects.push(parts.join(';'));
  }
  return effects.join('|');
}

function structuredRawFromBody(body, level) {
  const num = (key, label, min, max) =>
    requireInt(body[`lvl${level}_${key}`], `Niveau ${level} — ${label}`, min, max);
  const txt = (key) => String(body[`lvl${level}_${key}`] ?? '').trim();
  const bool = (key) => (truthyValue(body[`lvl${level}_${key}`]) ? 'true' : 'false');

  const pa = num('pa', 'Coût en PA', 0, 999);
  const poMin = num('poMin', 'Portée min', 0, 999);
  const poMax = num('poMax', 'Portée max', 0, 999);
  const ccRate = num('ccRate', 'Taux de coup critique', 0, 999);
  const ecRate = num('ecRate', "Taux d'échec critique", 0, 999);
  const maxByTurn = num('maxByTurn', 'Lancers max par tour', 0, 999);
  const maxByTarget = num('maxByTarget', 'Lancers max par cible', 0, 999);
  const cooldown = num('cooldown', 'Rechargement', 0, 9999);
  const requiredLevel = num('requiredLevel', 'Niveau requis', 0, 999);

  const rangeType = txt('rangeType');
  requireLength(rangeType, `Niveau ${level} — Type de portée`, 500);
  if (!/^[A-Za-z0-9_\-\s]*$/.test(rangeType)) {
    throw new ValidationError(`Niveau ${level} — Type de portée : caractères invalides.`);
  }

  const hidden11 = txt('hidden11') || '0';
  const hidden16 = txt('hidden16') || '-1';
  const hidden17 = txt('hidden17') || '18; 19; 3; 1; 41';
  for (const [key, value, fallback] of [
    ['interne 1', hidden11, '0'],
    ['interne 2', hidden16, '-1'],
    ['interne 3', hidden17, '18; 19; 3; 1; 41'],
  ]) {
    requireLength(value, `Niveau ${level} — Champ ${key}`, 200);
    if (/[,\r\n]/.test(value)) {
      throw new ValidationError(`Niveau ${level} — Champ ${key} invalide (${fallback}).`);
    }
  }

  const effects = effectsRawFromBody(body, `lvl${level}_eff`, level, 'Effets');
  const ccEffects = effectsRawFromBody(body, `lvl${level}_cc`, level, 'Effets en coup critique');

  return joinLevelFields([
    effects,
    ccEffects,
    pa,
    poMin,
    poMax,
    ccRate,
    ecRate,
    bool('line'),
    bool('los'),
    bool('emptyCell'),
    bool('modifPO'),
    hidden11,
    maxByTurn,
    maxByTarget,
    cooldown,
    rangeType,
    hidden16,
    hidden17,
    requiredLevel,
    bool('ecEndTurn'),
  ]);
}

// Le serveur (SpellData.parseSortStats) découpe le niveau sur les virgules.
// Seuls les champs 0 (effets) et 1 (effets CC) échappent au trim avant
// parseInt : la virgule qui les sépare doit être collée (format historique
// "...1d5+4,97;7;11;..., 5, 1, ..."), sinon parseEffect reçoit " 97" et fait
// planter le serveur de jeu au démarrage.
function normalizeEffectChain(raw) {
  const value = String(raw ?? '').trim();
  if (!value || value === '-1') return value;
  return value
    .split('|')
    .map((segment) =>
      segment
        .split(';')
        .map((part) => part.trim())
        .join(';'),
    )
    .join('|');
}

function joinLevelFields(fields) {
  const [effects, ccEffects, ...rest] = fields.map((field) => String(field).trim());
  if (ccEffects === undefined) return effects;
  let level = `${normalizeEffectChain(effects)},${normalizeEffectChain(ccEffects)}`;
  if (rest.length > 0) level += `, ${rest.join(', ')}`;
  return level;
}

function cleanLevel(value, level, required) {
  const raw = String(value ?? '').replace(/\r?\n/g, ' ').trim();
  if (!raw) {
    if (required) throw new ValidationError(`Niveau ${level} : contenu obligatoire.`);
    return '-1';
  }
  if (raw === '-1') return raw;
  const parts = raw.split(',');
  if (parts.length < 20) {
    throw new ValidationError(
      `Niveau ${level} : format invalide (20 champs séparés par des virgules attendus, ${parts.length} trouvé(s)).`,
    );
  }
  // Format standard : on normalise les espaces autour des virgules et on
  // recolle les effets à leurs effets CC (sinon crash serveur).
  if (parts.length === 20) return joinLevelFields(parts);
  // Anciens formats exotiques (> 20 champs) : conservés tels quels.
  return raw;
}

function levelRawFromBody(body, level) {
  const modeRaw = body[`lvl${level}_mode`];
  if (modeRaw === undefined) {
    // Ancien format de formulaire (champ brut lvlN) : conservé pour compatibilité.
    return cleanLevel(body[`lvl${level}`], level, level <= 4);
  }
  let mode = String(modeRaw);
  if (mode === 'absent' && truthyValue(body[`lvl${level}_enabled`])) mode = 'structured';

  if (mode === 'absent') {
    if (level <= 4) throw new ValidationError(`Niveau ${level} : niveau obligatoire.`);
    return '-1';
  }
  if (mode === 'raw') {
    return cleanLevel(body[`lvl${level}_raw`], level, true);
  }
  if (mode === 'structured') {
    return structuredRawFromBody(body, level);
  }
  throw new ValidationError(`Niveau ${level} : mode d'édition inconnu.`);
}

function levelViewFromBody(body, level) {
  const modeRaw = body[`lvl${level}_mode`];
  if (modeRaw === undefined) {
    return makeLevelView(level, parseLevel(body[`lvl${level}`] ?? '-1'));
  }
  let mode = String(modeRaw);
  if (mode === 'absent' && truthyValue(body[`lvl${level}_enabled`])) mode = 'structured';

  if (mode === 'absent') {
    return makeLevelView(level, { kind: 'absent', raw: '-1' });
  }
  if (mode === 'raw') {
    return makeLevelView(level, {
      kind: 'raw',
      raw: String(body[`lvl${level}_raw`] ?? ''),
    });
  }
  if (mode === 'structured') {
    const txt = (key) => String(body[`lvl${level}_${key}`] ?? '');
    const data = {
      kind: 'structured',
      raw: '',
      effects: collectEffectRows(body, `lvl${level}_eff`),
      ccEffects: collectEffectRows(body, `lvl${level}_cc`),
      pa: txt('pa'),
      poMin: txt('poMin'),
      poMax: txt('poMax'),
      ccRate: txt('ccRate'),
      ecRate: txt('ecRate'),
      line: truthyValue(body[`lvl${level}_line`]),
      los: truthyValue(body[`lvl${level}_los`]),
      emptyCell: truthyValue(body[`lvl${level}_emptyCell`]),
      modifPO: truthyValue(body[`lvl${level}_modifPO`]),
      hidden11: txt('hidden11'),
      maxByTurn: txt('maxByTurn'),
      maxByTarget: txt('maxByTarget'),
      cooldown: txt('cooldown'),
      rangeType: txt('rangeType'),
      hidden16: txt('hidden16'),
      hidden17: txt('hidden17'),
      requiredLevel: txt('requiredLevel'),
      ecEndTurn: truthyValue(body[`lvl${level}_ecEndTurn`]),
    };
    return {
      level,
      present: true,
      mode: 'structured',
      onMode: 'structured',
      rawText: '',
      data,
      summary: levelSummary(data),
    };
  }
  return makeLevelView(level, { kind: 'absent', raw: '-1' });
}

function levelsFromBody(body) {
  const levels = [];
  for (let level = 1; level <= 6; level += 1) {
    levels.push(levelViewFromBody(body, level));
  }
  return levels;
}

function effectOptions() {
  return Object.entries(EFFECT_NAMES)
    .map(([value, label]) => ({ value, label }))
    .sort((a, b) => Number(a.value) - Number(b.value));
}

function spellFromBody(body, existing) {
  const text = (key) => String(body[key] ?? '').trim();

  const nom = text('nom');
  requireLength(nom, 'Nom', 100);

  const sprite = requireInt(body.sprite, 'Sprite', -1, 100000);
  const spriteInfos = text('spriteInfos');
  if (!spriteInfos) throw new ValidationError('Infos sprite : contenu obligatoire.');
  requireLength(spriteInfos, 'Infos sprite', 20);
  if (!/^[\d,\-\s]+$/.test(spriteInfos)) {
    throw new ValidationError('Infos sprite : format attendu "x,y,z" (nombres séparés par des virgules).');
  }

  const levels = {};
  for (let level = 1; level <= 6; level += 1) {
    levels[`lvl${level}`] = levelRawFromBody(body, level);
  }

  const effectTarget = text('effectTarget');
  requireLength(effectTarget, 'Cibles des effets', 300);
  if (effectTarget && !/^[\d;:,\-\s]+$/.test(effectTarget)) {
    throw new ValidationError('Cibles des effets : seuls les nombres et les séparateurs ; : , sont autorisés.');
  }

  const type = requireInt(body.type, 'Type', -100, 100);
  const duration = requireInt(body.duration, 'Durée', 0, 32767);

  const invalidState = text('invalid_state');
  requireLength(invalidState, 'États interdits', 255);
  if (invalidState && !/^-?\d+(,-?\d+)*$/.test(invalidState)) {
    throw new ValidationError('États interdits : liste de nombres séparés par des virgules attendue.');
  }

  const neededState = text('needed_state');
  requireLength(neededState, 'États requis', 255);
  if (neededState && !/^-?\d+(,-?\d+)*$/.test(neededState)) {
    throw new ValidationError('États requis : liste de nombres séparés par des virgules attendue.');
  }

  return {
    id: existing.id,
    nom,
    sprite,
    spriteInfos,
    ...levels,
    effectTarget,
    type,
    duration,
    invalid_state: invalidState,
    needed_state: neededState,
  };
}

module.exports = {
  CLASSES,
  COMMON_GROUP,
  OTHER_GROUP,
  spellIconUrl,
  classInfoForId,
  classByKey,
  normalizeText,
  filterSpells,
  groupSpells,
  buildTabCounts,
  formFromSpell,
  formFromBody,
  parseEffectChain,
  parseLevel,
  levelSummary,
  levelsFromSpell,
  levelsFromBody,
  effectOptions,
  spellFromBody,
};
