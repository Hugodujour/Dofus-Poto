'use strict';

const fs = require('fs');
const fsp = fs.promises;
const path = require('path');
const crypto = require('crypto');

function isPlainObject(value) {
  return value !== null && typeof value === 'object' && !Array.isArray(value);
}

function defaults() {
  return {
    greetingCooldownMinutes: 10,
    greetings: [],
    phrases: [],
    incarnamMessages: [],
    bots: [],
    conversations: [],
    incarnamConversations: [],
    travelEdges: {},
  };
}

function normalizeConfig(raw) {
  if (!isPlainObject(raw)) {
    throw new Error('La racine du fichier de configuration doit être un objet JSON.');
  }
  const data = { ...defaults(), ...raw };
  for (const key of ['greetings', 'phrases', 'incarnamMessages', 'bots', 'conversations', 'incarnamConversations']) {
    if (!Array.isArray(data[key])) {
      if (raw[key] === undefined) {
        data[key] = [];
      } else {
        throw new Error(`Le champ « ${key} » doit être un tableau.`);
      }
    }
  }
  if (!Number.isFinite(Number(data.greetingCooldownMinutes))) {
    data.greetingCooldownMinutes = 10;
  }
  if (!isPlainObject(data.travelEdges)) {
    data.travelEdges = {};
  }
  return data;
}

class BotStore {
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
      if (err.code === 'ENOENT') {
        throw new Error(`Fichier de configuration introuvable : ${this.filePath}`);
      }
      throw new Error(`Impossible de lire la configuration : ${err.message}`);
    }
    let parsed;
    try {
      parsed = JSON.parse(raw);
    } catch (err) {
      throw new Error(`JSON invalide dans ${this.filePath} : ${err.message}`);
    }
    return normalizeConfig(parsed);
  }

  save(data) {
    const run = this.writeQueue.then(() => this._write(data));
    this.writeQueue = run.catch(() => {});
    return run;
  }

  async _write(data) {
    const normalized = normalizeConfig(data);
    normalized.updatedAt = Date.now();

    const dir = path.dirname(this.filePath);
    try {
      const stat = await fsp.stat(dir);
      if (!stat.isDirectory()) {
        throw new Error(`Le chemin parent n'est pas un répertoire : ${dir}`);
      }
    } catch (err) {
      if (err.code === 'ENOENT') {
        throw new Error(`Répertoire introuvable : ${dir}`);
      }
      throw err;
    }

    const json = `${JSON.stringify(normalized, null, 2)}\n`;

    try {
      await fsp.copyFile(this.filePath, this.backupPath);
      await fsp.chmod(this.backupPath, 0o644).catch(() => {});
    } catch (err) {
      if (err.code !== 'ENOENT') {
        // Une sauvegarde impossible ne doit pas bloquer l'enregistrement.
        console.warn('[dofus-poto] sauvegarde impossible :', err.message);
      }
    }

    const tmp = `${this.filePath}.tmp-${process.pid}-${crypto.randomBytes(4).toString('hex')}`;
    try {
      await fsp.writeFile(tmp, json, { mode: 0o644, flag: 'wx' });
      await fsp.chmod(tmp, 0o644).catch(() => {});
      try {
        await fsp.rename(tmp, this.filePath);
      } catch (renameErr) {
        // Certains montages Windows refusent le rename : écriture directe en secours.
        await fsp.writeFile(this.filePath, json, { mode: 0o644 });
        await fsp.unlink(tmp).catch(() => {});
      }
      await fsp.chmod(this.filePath, 0o644).catch(() => {});
    } catch (err) {
      await fsp.unlink(tmp).catch(() => {});
      throw new Error(`Impossible d'enregistrer la configuration : ${err.message}`);
    }

    return normalized;
  }
}

module.exports = { BotStore, normalizeConfig, isPlainObject };
