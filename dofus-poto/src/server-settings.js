'use strict';

const fs = require('fs');
const fsp = fs.promises;
const path = require('path');
const crypto = require('crypto');
const { ValidationError, truthy } = require('./domain');

const SERVER_SECTIONS = [
  {
    key: 'rates',
    title: 'Rates & économie',
    description: "Multiplicateurs appliqués en direct par le serveur de jeu (combats, drops, kamas, métiers, forgemagie, honneur).",
    fields: [
      { key: 'xp', label: 'Expérience (XP)', type: 'int', min: 0, max: 32000, default: 1, suffix: 'x', hint: 'XP gagnée en combat, via les objets et les métiers.' },
      { key: 'drop', label: 'Drop', type: 'int', min: 0, max: 32000, default: 1, suffix: 'x', hint: 'Multiplicateur des chances de drop.' },
      { key: 'prospectThreshold', label: 'Seuil de prospection (dropThreshold)', type: 'float', min: 0, max: 100000, step: '0.01', default: 1, hint: "Seuil de prospection requis pour qu'un objet tombe. 0 supprime le seuil." },
      { key: 'kamas', label: 'Kamas', type: 'int', min: 0, max: 32000, default: 1, suffix: 'x', hint: 'Multiplicateur des kamas gagnés en combat.' },
      { key: 'job', label: 'Métiers / crafts', type: 'int', min: 0, max: 32000, default: 1, suffix: 'x', hint: 'XP gagnée avec les métiers et les crafts.' },
      { key: 'fm', label: 'Forgemagie', type: 'int', min: 0, max: 32000, default: 1, suffix: 'x', hint: 'Multiplicateur de forgemagie.' },
      { key: 'honor', label: 'Honneur', type: 'int', min: 0, max: 32000, default: 1, suffix: 'x', hint: "Points d'honneur gagnés." },
    ],
  },
  {
    key: 'character',
    title: 'Nouveaux personnages',
    description: "Valeurs appliquées à la création d'un personnage et message d'accueil.",
    fields: [
      { key: 'startLevel', label: 'Niveau de départ', type: 'int', min: 1, max: 200, default: 1 },
      { key: 'startKamas', label: 'Kamas de départ', type: 'int', min: 0, max: 2000000000, default: 0, suffix: 'kamas' },
      { key: 'startMessage', label: "Message d'accueil", type: 'text', maxLength: 500, default: 'Welcome to StarLoco !', hint: 'Affiché à la connexion. Vide = message par défaut du client.' },
      { key: 'startMap', label: 'Carte de départ', type: 'int', min: -1, max: 100000000, default: -1, hint: '-1 = carte de départ selon la classe.' },
      { key: 'startCell', label: 'Cellule de départ', type: 'int', min: -1, max: 100000, default: -1, hint: '-1 = cellule de départ selon la classe.' },
    ],
  },
  {
    key: 'gameplay',
    title: 'Gameplay & limites',
    description: 'Options générales de jeu rechargées à chaud.',
    fields: [
      { key: 'limitByIp', label: 'Limite de personnages par IP', type: 'int', min: -1, max: 1000, default: 8, hint: '-1 = aucune limite.' },
      { key: 'timeByTurn', label: 'Temps par tour', type: 'int', min: 1, max: 300, default: 30, suffix: 's' },
      { key: 'maxPets', label: 'Maximum de pets', type: 'bool', default: false, hint: 'Limite les familiers équipés.' },
      { key: 'allZaap', label: 'Tous les zaaps débloqués', type: 'bool', default: false },
      { key: 'allEmotes', label: 'Toutes les émotes débloquées', type: 'bool', default: false },
      { key: 'allowMulePvp', label: 'Autoriser le PvP entre mules', type: 'bool', default: false },
      { key: 'subscription', label: 'Abonnement obligatoire', type: 'bool', default: false },
      { key: 'resetLimit', label: 'Reset des limites', type: 'bool', default: true },
      { key: 'autoReboot', label: 'Redémarrage automatique', type: 'bool', default: false },
    ],
  },
  {
    key: 'modes',
    title: 'Modes & événements',
    description: 'Active les modes saisonniers et événements du serveur.',
    fields: [
      { key: 'christmas', label: 'Mode Noël', type: 'bool', default: false },
      { key: 'halloween', label: 'Mode Halloween', type: 'bool', default: false },
      { key: 'heroic', label: 'Mode héroïque', type: 'bool', default: false },
      { key: 'event', label: 'Événements automatiques', type: 'bool', default: false },
      { key: 'timeBetweenEvent', label: 'Intervalle entre événements', type: 'int', min: 1, max: 86400, default: 60, suffix: 's' },
    ],
  },
  {
    key: 'botChat',
    title: 'Agent conversationnel des bots',
    description: "Réponses générées par un modèle local (Ollama) quand un joueur parle à un bot ou au bot le plus proche (chat local, canal Incarnam ou message privé), avec mémoire de la conversation par joueur et par bot.",
    fields: [
      { key: 'enabled', label: 'Activer l\'agent conversationnel', type: 'bool', default: true, hint: 'Désactive les réponses générées sans couper les phrases et conversations des bots.' },
      { key: 'url', label: 'URL du serveur Ollama', type: 'text', maxLength: 300, default: 'http://host.docker.internal:11434', hint: 'Depuis le conteneur game, Ollama tourne sur la machine hôte (http://host.docker.internal:11434).' },
      { key: 'model', label: 'Modèle Ollama', type: 'text', maxLength: 120, default: 'gemma3:1b', hint: 'Conseillé pour 100 % RAM : gemma3:1b (~0,8 Go, bon français, réponse ~0,2-3 s CPU). Plus puissant mais plus lent en RAM : gemma3:4b (7-8 s).' },
      { key: 'timeoutMs', label: 'Délai maximum de génération', type: 'int', min: 1000, max: 60000, default: 15000, suffix: 'ms' },
      { key: 'cooldownMs', label: 'Délai minimum entre deux requêtes d\'un bot', type: 'int', min: 0, max: 60000, default: 1000, suffix: 'ms' },
      { key: 'gpuLayers', label: 'Couches GPU (num_gpu)', type: 'int', min: 0, max: 200, default: 0, hint: '0 = 100 % RAM (CPU, aucune VRAM). Pour gemma3:4b : 14 = ~59 % RAM, 99 = 100 % GPU.' },
      { key: 'replyDelayMinMs', label: 'Délai minimum avant la réponse', type: 'int', min: 3000, max: 30000, default: 3000, suffix: 'ms', hint: 'Minimum imposé : 3000 ms (jamais de réponse instantanée).' },
      { key: 'replyDelayMaxMs', label: 'Délai maximum avant la réponse', type: 'int', min: 3000, max: 30000, default: 4000, suffix: 'ms', hint: 'Délai total aléatoire entre le message du joueur et la réponse du bot (3 à 4 s par défaut).' },
      { key: 'maxChars', label: 'Longueur maximale d\'une réponse', type: 'int', min: 40, max: 500, default: 180, suffix: 'caractères' },
      { key: 'contextLines', label: 'Lignes de chat de la carte envoyées au modèle', type: 'int', min: 0, max: 12, default: 4 },
      { key: 'memoryTurns', label: 'Échanges mémorisés par joueur et par bot', type: 'int', min: 0, max: 20, default: 8, hint: 'Chaque échange = message du joueur + réponse du bot. 0 désactive la mémoire.' },
      { key: 'memoryMinutes', label: 'Durée de la mémoire d\'une conversation', type: 'int', min: 1, max: 240, default: 30, suffix: 'min', hint: 'Après ce délai sans échange, le bot oublie la conversation avec ce joueur.' },
      { key: 'followUpEnabled', label: 'Relances proactives des bots', type: 'bool', default: true, hint: 'Après un échange, le bot peut relancer le joueur quelques minutes plus tard s\'il est resté près de lui.' },
      { key: 'followUpMinutes', label: 'Délai avant une relance', type: 'int', min: 1, max: 30, default: 3, suffix: 'min', hint: 'Délai approximatif avant la relance (une seule relance par échange).' },
      { key: 'temperature', label: 'Créativité (température)', type: 'float', min: 0, max: 2, step: '0.05', default: 0.8 },
      { key: 'extraPrompt', label: 'Consignes supplémentaires (optionnel)', type: 'text', maxLength: 600, default: '', hint: 'Ajoutées au rôle de tous les bots (univers, ton, interdictions...).' },
    ],
  },
  {
    key: 'companion',
    title: 'Compagnon / mercenaire (/compagnon)',
    description: "Compagnon PNJ allié invoqué par la commande /compagnon (ou .compagnon) : il suit le joueur, combat à ses côtés et joue en Eniripsa Feu. Un seul compagnon actif par joueur.",
    fields: [
      { key: 'companionEnabled', label: 'Activer le compagnon', type: 'bool', default: true, hint: 'Désactive la commande /compagnon sans couper les bots existants.' },
      { key: 'companionMaxActive', label: 'Nombre maximum de compagnons actifs', type: 'int', min: 1, max: 1000, default: 100, hint: 'Limite globale de compagnons simultanés sur le serveur (toujours 1 maximum par joueur).' },
      { key: 'companionLevelOffset', label: 'Décalage de niveau du compagnon', type: 'int', min: -199, max: 199, default: 0, hint: '0 = même niveau que le joueur. Le niveau final est borné entre 1 et 200.' },
      { key: 'companionAllowedClasses', label: 'Classes autorisées', type: 'text', maxLength: 100, default: '7', hint: 'IDs de classes séparés par des virgules (7 = Eniripsa, seule classe implémentée pour le moment).' },
    ],
  },
];

function isPlainObject(value) {
  return value !== null && typeof value === 'object' && !Array.isArray(value);
}

function fieldLabel(section, field) {
  return `${section.title} · ${field.label}`;
}

function coerceField(section, field, raw) {
  if (field.type === 'bool') {
    if (typeof raw === 'boolean') return raw;
    if (raw === 'true' || raw === 'false') return raw === 'true';
    throw new Error(`${fieldLabel(section, field)} : booléen attendu.`);
  }
  if (field.type === 'text') {
    if (typeof raw !== 'string') throw new Error(`${fieldLabel(section, field)} : texte attendu.`);
    const value = raw.trim();
    if (value.length > field.maxLength) {
      throw new Error(`${fieldLabel(section, field)} : ${field.maxLength} caractères maximum.`);
    }
    return value;
  }
  if (field.type === 'int' || field.type === 'float') {
    let value;
    if (typeof raw === 'number') {
      value = raw;
    } else if (typeof raw === 'string' && raw.trim() !== '') {
      value = Number(raw.trim());
    } else {
      throw new Error(`${fieldLabel(section, field)} : nombre attendu.`);
    }
    if (!Number.isFinite(value)) throw new Error(`${fieldLabel(section, field)} : nombre invalide.`);
    if (field.type === 'int' && !Number.isInteger(value)) {
      throw new Error(`${fieldLabel(section, field)} : nombre entier attendu.`);
    }
    if (value < field.min || value > field.max) {
      throw new Error(`${fieldLabel(section, field)} : doit être compris entre ${field.min} et ${field.max}.`);
    }
    return value;
  }
  throw new Error('Type de champ inconnu.');
}

function defaults() {
  const out = {};
  for (const section of SERVER_SECTIONS) {
    out[section.key] = {};
    for (const field of section.fields) out[section.key][field.key] = field.default;
  }
  return out;
}

function normalizeSettings(raw) {
  if (!isPlainObject(raw)) throw new Error('La configuration serveur doit être un objet JSON.');
  const out = {};
  for (const section of SERVER_SECTIONS) {
    const source = raw[section.key] === undefined ? {} : raw[section.key];
    if (!isPlainObject(source)) {
      throw new Error(`La section « ${section.key} » doit être un objet JSON.`);
    }
    out[section.key] = {};
    for (const field of section.fields) {
      const value = source[field.key];
      if (value === undefined || value === null) {
        out[section.key][field.key] = field.default;
      } else {
        try {
          out[section.key][field.key] = coerceField(section, field, value);
        } catch (err) {
          throw new Error(err.message);
        }
      }
    }
  }
  if (raw.updatedAt !== undefined) out.updatedAt = Number(raw.updatedAt) || 0;
  return out;
}

function formFromSettings(settings) {
  const out = {};
  for (const section of SERVER_SECTIONS) {
    out[section.key] = {};
    for (const field of section.fields) {
      out[section.key][field.key] = settings[section.key]?.[field.key] ?? field.default;
    }
  }
  return out;
}

function formFromBody(body) {
  const out = {};
  for (const section of SERVER_SECTIONS) {
    out[section.key] = {};
    for (const field of section.fields) {
      if (field.type === 'bool') {
        out[section.key][field.key] = truthy(body[field.key]);
      } else {
        out[section.key][field.key] = String(body[field.key] ?? '').trim();
      }
    }
  }
  return out;
}

function settingsFromBody(body) {
  const out = {};
  for (const section of SERVER_SECTIONS) {
    const source = {};
    for (const field of section.fields) {
      if (field.type === 'bool') {
        source[field.key] = truthy(body[field.key]);
      } else {
        source[field.key] = String(body[field.key] ?? '').trim();
      }
    }
    out[section.key] = {};
    for (const field of section.fields) {
      try {
        out[section.key][field.key] = coerceField(section, field, source[field.key]);
      } catch (err) {
        throw new ValidationError(err.message);
      }
    }
  }
  return out;
}

class ServerSettingsStore {
  constructor(filePath) {
    this.filePath = filePath;
    this.backupPath = `${filePath}.bak`;
    this.writeQueue = Promise.resolve();
  }

  async load() {
    let raw;
    try {
      raw = await fsp.readFile(this.filePath, 'utf8');
    } catch (err) {
      if (err.code === 'ENOENT') throw new Error(`Fichier de réglages serveur introuvable : ${this.filePath}`);
      throw new Error(`Impossible de lire les réglages serveur : ${err.message}`);
    }
    let parsed;
    try {
      parsed = JSON.parse(raw);
    } catch (err) {
      throw new Error(`JSON invalide dans ${this.filePath} : ${err.message}`);
    }
    try {
      return normalizeSettings(parsed);
    } catch (err) {
      throw new Error(`Réglages serveur invalides : ${err.message}`);
    }
  }

  save(data) {
    const run = this.writeQueue.then(() => this._write(data));
    this.writeQueue = run.catch(() => {});
    return run;
  }

  async _write(data) {
    let normalized;
    try {
      normalized = normalizeSettings(data);
    } catch (err) {
      throw new ValidationError(err.message);
    }
    normalized.updatedAt = Date.now();

    const dir = path.dirname(this.filePath);
    try {
      const stat = await fsp.stat(dir);
      if (!stat.isDirectory()) throw new Error(`Le chemin parent n'est pas un répertoire : ${dir}`);
    } catch (err) {
      if (err.code === 'ENOENT') throw new Error(`Répertoire introuvable : ${dir}`);
      throw err;
    }

    const json = `${JSON.stringify(normalized, null, 2)}\n`;
    try {
      await fsp.copyFile(this.filePath, this.backupPath);
      await fsp.chmod(this.backupPath, 0o644).catch(() => {});
    } catch (err) {
      if (err.code !== 'ENOENT') console.warn('[dofus-poto] sauvegarde serveur impossible :', err.message);
    }

    const tmp = `${this.filePath}.tmp-${process.pid}-${crypto.randomBytes(4).toString('hex')}`;
    try {
      await fsp.writeFile(tmp, json, { mode: 0o644, flag: 'wx' });
      await fsp.chmod(tmp, 0o644).catch(() => {});
      try {
        await fsp.rename(tmp, this.filePath);
      } catch (renameErr) {
        await fsp.writeFile(this.filePath, json, { mode: 0o644 });
        await fsp.unlink(tmp).catch(() => {});
      }
      await fsp.chmod(this.filePath, 0o644).catch(() => {});
    } catch (err) {
      await fsp.unlink(tmp).catch(() => {});
      throw new Error(`Impossible d'enregistrer les réglages serveur : ${err.message}`);
    }
    return normalized;
  }
}

module.exports = {
  SERVER_SECTIONS,
  defaults,
  normalizeSettings,
  formFromSettings,
  formFromBody,
  settingsFromBody,
  ServerSettingsStore,
};
