'use strict';

const { normalizeConfig, isPlainObject } = require('./bot-store');

class ValidationError extends Error {
  constructor(message) {
    super(message);
    this.name = 'ValidationError';
  }
}

const BREEDS = [
  null,
  'Féca',
  'Osamodas',
  'Enutrof',
  'Sram',
  'Xélor',
  'Ecaflip',
  'Eniripsa',
  'Iop',
  'Crâ',
  'Sadida',
  'Sacrieur',
  'Pandawa',
];

function truthy(value) {
  return value === true || value === 1 || value === '1' || value === 'on' || value === 'true';
}

function toInt(value, fallback = 0) {
  if (typeof value === 'number' && Number.isFinite(value)) return Math.trunc(value);
  if (typeof value === 'string' && /^-?\d+$/.test(value.trim())) return Number.parseInt(value.trim(), 10);
  return fallback;
}

function splitLines(value) {
  return String(value ?? '')
    .replace(/\r\n?/g, '\n')
    .split('\n')
    .map((line) => line.trim())
    .filter(Boolean);
}

function parseIntList(value) {
  const out = [];
  for (const part of String(value ?? '').split(/[\s,;]+/)) {
    if (/^\d+$/.test(part)) {
      const n = Number.parseInt(part, 10);
      if (n > 0) out.push(n);
    }
  }
  return out;
}

function parseCast(value) {
  const out = [];
  for (const part of String(value ?? '').split(/[\r\n,;]+/)) {
    const name = part.trim();
    if (name && !out.includes(name)) out.push(name);
  }
  return out;
}

function parseStoryLines(value) {
  const lines = [];
  let number = 0;
  for (const rawLine of String(value ?? '').replace(/\r\n?/g, '\n').split('\n')) {
    number++;
    const raw = rawLine.trim();
    if (!raw) continue;
    const parts = raw.split('|');
    let from;
    let delay;
    let text;
    if (parts.length === 2) {
      from = parts[0].trim();
      delay = 2400;
      text = parts[1].trim();
    } else if (parts.length >= 3) {
      from = parts[0].trim();
      if (!/^\d+$/.test(parts[1].trim())) {
        throw new ValidationError(`Ligne ${number} : le délai doit être un nombre de millisecondes.`);
      }
      delay = Number.parseInt(parts[1].trim(), 10);
      text = parts.slice(2).join('|').trim();
    } else {
      throw new ValidationError(`Ligne ${number} : format attendu « Personnage | délai_ms | texte ».`);
    }
    if (!from || !text) {
      throw new ValidationError(`Ligne ${number} : personnage ou texte manquant.`);
    }
    lines.push({ from, text, delayMs: delay });
  }
  if (!lines.length) {
    throw new ValidationError('La conversation doit contenir au moins une réplique.');
  }
  return lines;
}

function breedLabel(breed) {
  return BREEDS[toInt(breed)] || `Classe ${breed}`;
}

function sexLabel(sex) {
  return toInt(sex) === 1 ? 'Masculin' : 'Féminin';
}

function botTypeLabel(bot) {
  if (bot.merchant) return 'Marchand';
  if (bot.mobFighter) return 'Combattant';
  if (bot.zaapTraveler) return 'Voyageur zaap';
  if (!bot.traveler) return 'Statique';
  if (bot.teleportBack) return 'Convoi Astrub';
  return 'Voyageur';
}

function botRouteLabel(bot) {
  if (bot.zaapTraveler && bot.mapId) {
    return `zaap #${bot.mapId}`;
  }
  if (bot.traveler && Array.isArray(bot.route)) {
    return bot.route.map((id) => `#${id}`).join(' → ');
  }
  return `#${bot.mapId || '?'}`;
}

function isBotEnabled(bot) {
  return bot.enabled === undefined ? true : Boolean(bot.enabled);
}

function isConversationEnabled(conv) {
  return conv.enabled === undefined ? true : Boolean(conv.enabled);
}

function botFormFromBot(bot) {
  const colors = Array.isArray(bot.colors) ? bot.colors : [];
  return {
    name: String(bot.name ?? ''),
    enabled: isBotEnabled(bot),
    breed: toInt(bot.breed, 1),
    sex: toInt(bot.sex, 0),
    level: toInt(bot.level, 1),
    colors: [String(colors[0] ?? '-1'), String(colors[1] ?? '-1'), String(colors[2] ?? '-1')],
    traveler: Boolean(bot.traveler),
    lumberjack: Boolean(bot.lumberjack),
    mapId: toInt(bot.mapId, 0),
    cell: toInt(bot.cell, 0),
    route: Array.isArray(bot.route) ? bot.route.join(', ') : '',
    teleportBack: Boolean(bot.teleportBack),
    returnCell: toInt(bot.returnCell, 0),
    dwellMin: toInt(bot.dwellMinMs, 6000),
    dwellMax: toInt(bot.dwellMaxMs, 20000),
    startIndex: toInt(bot.startIndex, 0),
    phrases: (Array.isArray(bot.phrases) ? bot.phrases : []).join('\n'),
    greetings: (Array.isArray(bot.greetings) ? bot.greetings : []).join('\n'),
    aiEnabled: bot.aiEnabled === undefined ? true : Boolean(bot.aiEnabled),
    aiPrompt: String(bot.aiPrompt ?? ''),
  };
}

function emptyBotForm() {
  return botFormFromBot({
    name: '',
    enabled: true,
    breed: 1,
    sex: 0,
    level: 1,
    colors: ['-1', '-1', '-1'],
  });
}

function botFormFromBody(body) {
  const traveler = truthy(body.traveler);
  return {
    name: String(body.name ?? '').trim(),
    enabled: truthy(body.enabled),
    breed: toInt(body.breed, 1),
    sex: toInt(body.sex, 0),
    level: toInt(body.level, 1),
    colors: [String(body.color0 ?? '-1'), String(body.color1 ?? '-1'), String(body.color2 ?? '-1')],
    traveler,
    lumberjack: truthy(body.lumberjack),
    mapId: toInt(body.mapId, 0),
    cell: traveler ? toInt(body.cellTraveler, 0) : toInt(body.cell, 0),
    route: String(body.route ?? ''),
    teleportBack: truthy(body.teleport_back),
    returnCell: toInt(body.return_cell, 0),
    dwellMin: toInt(body.dwell_min, 6000),
    dwellMax: toInt(body.dwell_max, 20000),
    startIndex: toInt(body.start_index, 0),
    phrases: String(body.phrases ?? ''),
    greetings: String(body.greetings ?? ''),
    aiEnabled: truthy(body.aiEnabled),
    aiPrompt: String(body.aiPrompt ?? ''),
  };
}

function findBotIndex(config, name) {
  return config.bots.findIndex((bot) => String(bot.name ?? '') === name);
}

function renameInConversations(config, oldName, newName) {
  if (!oldName || oldName === newName) return;
  for (const key of ['conversations', 'incarnamConversations']) {
    for (const conv of config[key]) {
      if (!Array.isArray(conv.cast)) conv.cast = [];
      conv.cast = conv.cast.map((member) => (member === oldName ? newName : member));
      if (!Array.isArray(conv.lines)) conv.lines = [];
      for (const line of conv.lines) {
        if (line && line.from === oldName) line.from = newName;
      }
    }
  }
}

function cleanDeletedBot(config, name) {
  let removedConversations = 0;
  for (const key of ['conversations', 'incarnamConversations']) {
    const kept = [];
    for (const conv of config[key]) {
      const cast = Array.isArray(conv.cast) ? conv.cast.filter((member) => member !== name) : [];
      const lines = Array.isArray(conv.lines) ? conv.lines.filter((line) => line && line.from !== name) : [];
      if (!cast.length || !lines.length) {
        removedConversations++;
        continue;
      }
      conv.cast = cast;
      conv.lines = lines;
      kept.push(conv);
    }
    config[key] = kept;
  }
  return removedConversations;
}

function saveBot(config, input, originalName = '') {
  const original = String(originalName || '').trim();
  const name = String(input.name ?? '').trim();
  if (!name) throw new ValidationError('Le nom du bot est obligatoire.');
  if ([...name].length > 40) throw new ValidationError('Le nom du bot ne doit pas dépasser 40 caractères.');
  if (/[\r\n\t|<>/]/.test(name)) throw new ValidationError('Le nom contient des caractères interdits.');

  let existingIndex = null;
  if (original) {
    existingIndex = findBotIndex(config, original);
    if (existingIndex === -1) throw new ValidationError(`Bot introuvable : ${original}`);
  }
  const duplicate = config.bots.findIndex(
    (bot, index) => index !== existingIndex && String(bot.name ?? '').toLowerCase() === name.toLowerCase(),
  );
  if (duplicate !== -1) throw new ValidationError(`Un bot porte déjà ce nom : ${name}`);
  const existingBot = existingIndex !== null ? config.bots[existingIndex] : null;

  const breed = Number.parseInt(input.breed, 10);
  const sex = Number.parseInt(input.sex, 10);
  const level = Number.parseInt(input.level, 10);
  if (!Number.isInteger(breed) || breed < 1 || breed > 12) throw new ValidationError('Classe invalide (1 à 12).');
  if (sex !== 0 && sex !== 1) throw new ValidationError('Sexe invalide.');
  if (!Number.isInteger(level) || level < 1 || level > 200) throw new ValidationError('Niveau invalide (1 à 200).');

  const colors = [];
  for (let i = 0; i < 3; i++) {
    const raw = String(input[`color${i}`] ?? '-1').trim().toLowerCase();
    if (!raw || raw === '-1' || raw === 'none') {
      colors.push('-1');
    } else if (/^[0-9a-f]{6}$/.test(raw)) {
      colors.push(raw);
    } else {
      throw new ValidationError(`Couleur ${i + 1} invalide : utilisez 6 caractères hexadécimaux ou -1.`);
    }
  }

  const traveler = truthy(input.traveler);
  const cell = Math.max(0, toInt(traveler ? input.cellTraveler : input.cell, 0));
  const aiPrompt = String(input.aiPrompt ?? '').trim();
  if ([...aiPrompt].length > 500) {
    throw new ValidationError("Les instructions IA du bot ne doivent pas dépasser 500 caractères.");
  }
  const bot = {
    name,
    enabled: truthy(input.enabled),
    breed,
    sex,
    level,
    colors,
    aiEnabled: truthy(input.aiEnabled),
  };
  if (aiPrompt) bot.aiPrompt = aiPrompt;

  if (traveler && existingBot && existingBot.zaapTraveler) {
    // Les voyageurs de zaap sont generes par bot/generate-bots.js : on preserve
    // leurs parametres (carte du zaap, timings) lors d'une edition dans le panneau.
    bot.traveler = true;
    bot.zaapTraveler = true;
    bot.mapId = toInt(existingBot.mapId, 0);
    for (const key of ['dwellMinMs', 'dwellMaxMs', 'respawnMinMs', 'respawnMaxMs']) {
      if (existingBot[key] !== undefined) bot[key] = existingBot[key];
    }
    if (existingBot.cell !== undefined) bot.cell = existingBot.cell;
  } else if (traveler) {
    const route = parseIntList(input.route);
    if (route.length < 2) {
      throw new ValidationError("Un bot voyageur doit avoir une route d'au moins deux identifiants de carte.");
    }
    bot.traveler = true;
    bot.route = route;
    if (truthy(input.teleport_back)) {
      bot.teleportBack = true;
      if (cell > 0) bot.cell = cell;
      const returnCell = Math.max(0, toInt(input.return_cell, 0));
      if (returnCell > 0) bot.returnCell = returnCell;
      const dwellMin = Math.max(0, toInt(input.dwell_min, 6000));
      const dwellMax = Math.max(dwellMin, toInt(input.dwell_max, 20000));
      bot.dwellMinMs = dwellMin;
      bot.dwellMaxMs = dwellMax;
    } else if (cell > 0) {
      bot.cell = cell;
    }
    const startIndex = Math.max(0, Math.min(route.length - 1, toInt(input.start_index, 0)));
    if (startIndex > 0) bot.startIndex = startIndex;
  } else {
    const mapId = toInt(input.mapId, 0);
    if (mapId <= 0) throw new ValidationError('Une carte (mapId) est obligatoire pour un bot statique.');
    bot.mapId = mapId;
    if (cell > 0) bot.cell = cell;
    if (truthy(input.lumberjack)) bot.lumberjack = true;
    // Les marchands (mode marchand) sont generes par bot/generate-bots.js :
    // on conserve leurs articles et leur drapeau lors d'une edition dans le panneau.
    if (existingBot && existingBot.merchant) {
      bot.merchant = true;
      if (Array.isArray(existingBot.merchantItems)) bot.merchantItems = existingBot.merchantItems;
      if (typeof existingBot.merchantMessage === 'string' && existingBot.merchantMessage) {
        bot.merchantMessage = existingBot.merchantMessage;
      }
      if (typeof existingBot.merchantCity === 'string' && existingBot.merchantCity) {
        bot.merchantCity = existingBot.merchantCity;
      }
      if (existingBot.merchantMessageIntervalSeconds !== undefined) {
        bot.merchantMessageIntervalSeconds = existingBot.merchantMessageIntervalSeconds;
      }
    }
    // Preserver les drapeaux de recolte non affiches dans le formulaire.
    if (existingBot) {
      for (const key of ['farmer', 'fisher', 'fishingCell', 'silent', 'mobFighter']) {
        if (existingBot[key] !== undefined) bot[key] = existingBot[key];
      }
    }
  }

  const phrases = splitLines(input.phrases);
  const greetings = splitLines(input.greetings);
  if (phrases.length) bot.phrases = phrases;
  if (greetings.length) bot.greetings = greetings;

  let isNew = false;
  if (existingIndex === null) {
    config.bots.push(bot);
    isNew = true;
  } else {
    config.bots[existingIndex] = bot;
    renameInConversations(config, original, name);
  }
  return { name, isNew };
}

function toggleBot(config, name) {
  const index = findBotIndex(config, name);
  if (index === -1) throw new ValidationError(`Bot introuvable : ${name}`);
  const bot = config.bots[index];
  const enabled = !isBotEnabled(bot);
  bot.enabled = enabled;
  return { name, enabled };
}

function deleteBot(config, name) {
  const index = findBotIndex(config, name);
  if (index === -1) throw new ValidationError(`Bot introuvable : ${name}`);
  config.bots.splice(index, 1);
  const removedConversations = cleanDeletedBot(config, name);
  return { name, removedConversations };
}

function saveSettings(config, input) {
  const cooldown = Number.parseInt(input.greetingCooldownMinutes, 10);
  if (!Number.isInteger(cooldown) || cooldown < 0 || cooldown > 1440) {
    throw new ValidationError('Le délai de salutation doit être compris entre 0 et 1440 minutes.');
  }
  config.greetingCooldownMinutes = cooldown;
  config.phrases = splitLines(input.phrases);
  config.incarnamMessages = splitLines(input.incarnamMessages);
  config.greetings = splitLines(input.greetings);
}

function kindKey(kind) {
  return kind === 'incarnam' ? 'incarnamConversations' : 'conversations';
}

function normalizeKind(kind) {
  return kind === 'incarnam' ? 'incarnam' : 'local';
}

function emptyConversationForm(kind = 'local') {
  return {
    kind: normalizeKind(kind),
    index: -1,
    id: '',
    enabled: true,
    mapId: 0,
    cooldown: 120,
    cast: '',
    linesText: '',
  };
}

function conversationFormFromConv(conv, kind, index) {
  const lines = Array.isArray(conv.lines) ? conv.lines : [];
  return {
    kind: normalizeKind(kind),
    index,
    id: String(conv.id ?? ''),
    enabled: isConversationEnabled(conv),
    mapId: toInt(conv.mapId, 0),
    cooldown: toInt(conv.cooldownSeconds, 120),
    cast: (Array.isArray(conv.cast) ? conv.cast : []).join(', '),
    linesText: lines
      .map((line) => `${line.from ?? ''}|${toInt(line.delayMs, 2400)}|${line.text ?? ''}`)
      .join('\n'),
  };
}

function conversationFormFromBody(body) {
  return {
    kind: normalizeKind(body.kind),
    index: toInt(body.index, -1),
    id: String(body.id ?? '').trim(),
    enabled: truthy(body.enabled),
    mapId: toInt(body.mapId, 0),
    cooldown: toInt(body.cooldown, 120),
    cast: String(body.cast ?? ''),
    linesText: String(body.lines_text ?? ''),
  };
}

function saveConversation(config, input) {
  const kind = normalizeKind(input.kind);
  const key = kindKey(kind);
  const index = toInt(input.index, -1);
  const id = String(input.id ?? '').trim();
  if (!id || !/^[A-Za-z0-9_-]+$/.test(id)) {
    throw new ValidationError('Identifiant invalide (lettres, chiffres, _ et - uniquement).');
  }
  const duplicate = config[key].findIndex((conv, i) => i !== index && String(conv.id ?? '') === id);
  if (duplicate !== -1) throw new ValidationError(`Une conversation porte déjà cet identifiant : ${id}`);

  const cast = parseCast(input.cast);
  if (!cast.length) throw new ValidationError('Le casting doit contenir au moins un bot.');
  const known = new Set(config.bots.map((bot) => String(bot.name ?? '')));
  for (const member of cast) {
    if (!known.has(member)) throw new ValidationError(`Bot inconnu dans le casting : ${member}`);
  }
  const lines = parseStoryLines(input.lines_text);
  for (const line of lines) {
    if (!cast.includes(line.from)) {
      throw new ValidationError(`${line.from} parle mais ne fait pas partie du casting.`);
    }
  }

  const conv = {
    id,
    enabled: truthy(input.enabled),
  };
  if (kind === 'local') conv.mapId = Math.max(0, toInt(input.mapId, 0));
  conv.cast = cast;
  conv.cooldownSeconds = Math.max(20, toInt(input.cooldown, 120));
  conv.lines = lines;

  if (index >= 0 && index < config[key].length) {
    config[key][index] = conv;
  } else if (index === -1) {
    config[key].push(conv);
  } else {
    throw new ValidationError('Conversation introuvable.');
  }
  return { id, kind, index: index === -1 ? config[key].length - 1 : index };
}

function toggleConversation(config, kind, index) {
  const key = kindKey(normalizeKind(kind));
  const i = toInt(index, -1);
  if (i < 0 || i >= config[key].length) throw new ValidationError('Conversation introuvable.');
  const conv = config[key][i];
  const enabled = !isConversationEnabled(conv);
  conv.enabled = enabled;
  return { id: String(conv.id ?? ''), enabled };
}

function deleteConversation(config, kind, index) {
  const key = kindKey(normalizeKind(kind));
  const i = toInt(index, -1);
  if (i < 0 || i >= config[key].length) throw new ValidationError('Conversation introuvable.');
  const id = String(config[key][i].id ?? '');
  config[key].splice(i, 1);
  return { id };
}

function applyRawJson(rawText) {
  let parsed;
  try {
    parsed = JSON.parse(String(rawText ?? ''));
  } catch (err) {
    throw new ValidationError(`JSON invalide : ${err.message}`);
  }
  if (!isPlainObject(parsed)) {
    throw new ValidationError('La configuration doit être un objet JSON.');
  }
  for (const key of ['bots', 'conversations', 'incarnamConversations', 'phrases', 'incarnamMessages', 'greetings']) {
    if (!Array.isArray(parsed[key])) {
      throw new ValidationError(`Le champ « ${key} » doit être un tableau.`);
    }
  }
  if (parsed.travelEdges !== undefined && !isPlainObject(parsed.travelEdges)) {
    throw new ValidationError('Le champ « travelEdges » doit être un objet.');
  }
  try {
    return normalizeConfig(parsed);
  } catch (err) {
    throw new ValidationError(err.message);
  }
}

function stats(config) {
  let enabled = 0;
  let staticBots = 0;
  let travelers = 0;
  let convoys = 0;
  for (const bot of config.bots) {
    if (isBotEnabled(bot)) enabled++;
    if (bot.traveler) {
      travelers++;
      if (bot.teleportBack) convoys++;
    } else {
      staticBots++;
    }
  }
  return {
    totalBots: config.bots.length,
    enabledBots: enabled,
    disabledBots: config.bots.length - enabled,
    staticBots,
    travelers,
    convoys,
    localConversations: config.conversations.length,
    incarnamConversations: config.incarnamConversations.length,
    totalConversations: config.conversations.length + config.incarnamConversations.length,
    edgeMaps: Object.keys(config.travelEdges || {}).length,
  };
}

function topMaps(config, limit = 6) {
  const counts = new Map();
  for (const bot of config.bots) {
    if (!bot.traveler && bot.mapId) {
      const id = String(bot.mapId);
      counts.set(id, (counts.get(id) || 0) + 1);
    }
  }
  return [...counts.entries()]
    .map(([mapId, count]) => ({ mapId, count }))
    .sort((a, b) => b.count - a.count || Number(a.mapId) - Number(b.mapId))
    .slice(0, limit);
}

module.exports = {
  ValidationError,
  BREEDS,
  truthy,
  toInt,
  splitLines,
  parseIntList,
  parseCast,
  parseStoryLines,
  breedLabel,
  sexLabel,
  botTypeLabel,
  botRouteLabel,
  isBotEnabled,
  isConversationEnabled,
  botFormFromBot,
  emptyBotForm,
  botFormFromBody,
  findBotIndex,
  saveBot,
  toggleBot,
  deleteBot,
  saveSettings,
  normalizeKind,
  kindKey,
  emptyConversationForm,
  conversationFormFromConv,
  conversationFormFromBody,
  saveConversation,
  toggleConversation,
  deleteConversation,
  applyRawJson,
  stats,
  topMaps,
};
