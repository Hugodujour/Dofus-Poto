'use strict';

const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('fs');
const os = require('os');
const path = require('path');
const { BotStore } = require('../src/bot-store');
const serverSettings = require('../src/server-settings');

function tempDir() {
  return fs.mkdtempSync(path.join(os.tmpdir(), 'dofus-poto-test-'));
}

test('BotStore charge, sauvegarde, cree un backup et met updatedAt', async () => {
  const dir = tempDir();
  const file = path.join(dir, 'bots.json');
  const initial = { bots: [{ name: 'Toto', breed: 8, sex: 1, level: 1 }], conversations: [], travelEdges: { 10286: [] } };
  fs.writeFileSync(file, JSON.stringify(initial, null, 2));

  const store = new BotStore(file);
  const loaded = await store.load();
  assert.equal(loaded.bots.length, 1);
  assert.deepEqual(loaded.phrases, []);
  assert.ok(loaded.travelEdges['10286']);

  const saved = await store.save(loaded);
  assert.ok(saved.updatedAt > 0);
  assert.ok(fs.existsSync(`${file}.bak`));
  const reread = JSON.parse(fs.readFileSync(file, 'utf8'));
  assert.equal(reread.updatedAt, saved.updatedAt);
  assert.deepEqual(reread.bots[0].name, 'Toto');

  const before = JSON.parse(fs.readFileSync(`${file}.bak`, 'utf8'));
  assert.equal(before.updatedAt, undefined);
});

test('BotStore signale un JSON invalide et un fichier absent', async () => {
  const dir = tempDir();
  const bad = path.join(dir, 'bad.json');
  fs.writeFileSync(bad, '{oops');
  await assert.rejects(() => new BotStore(bad).load(), /JSON invalide/);
  await assert.rejects(() => new BotStore(path.join(dir, 'missing.json')).load(), /introuvable/);
});

test('ServerSettings formate, valide et sauvegarde les reglages', async () => {
  const defaults = serverSettings.defaults();
  const flatBody = {
    xp: '10',
    drop: '2',
    prospectThreshold: '0.5',
    kamas: '3',
    job: '4',
    fm: '5',
    honor: '6',
    startLevel: '1',
    startKamas: '1000',
    startMessage: ' Bienvenue ! ',
    startMap: '-1',
    startCell: '-1',
    limitByIp: '8',
    timeByTurn: '30',
    maxPets: '1',
    resetLimit: '1',
    autoReboot: '',
    timeBetweenEvent: '60',
    christmas: '',
    halloween: '1',
    heroic: '',
    event: '',
    enabled: '1',
    url: 'http://host.docker.internal:11434',
    model: 'gemma3:1b',
    timeoutMs: '15000',
    cooldownMs: '1000',
    gpuLayers: '0',
    replyDelayMinMs: '3000',
    replyDelayMaxMs: '4000',
    maxChars: '180',
    contextLines: '4',
    memoryTurns: '8',
    memoryMinutes: '30',
    followUpEnabled: '1',
    followUpMinutes: '3',
    temperature: '0.8',
    extraPrompt: '',
    companionEnabled: '1',
    companionMaxActive: '50',
    companionLevelOffset: '0',
    companionAllowedClasses: '7',
  };
  const form = serverSettings.settingsFromBody(flatBody);
  assert.equal(form.rates.xp, 10);
  assert.equal(form.rates.prospectThreshold, 0.5);
  assert.equal(form.character.startMessage, 'Bienvenue !');
  assert.equal(form.gameplay.maxPets, true);
  assert.equal(form.gameplay.resetLimit, true);
  assert.equal(form.gameplay.autoReboot, false);
  assert.equal(form.modes.halloween, true);
  assert.equal(form.botChat.enabled, true);
  assert.equal(form.botChat.model, 'gemma3:1b');
  assert.equal(form.botChat.gpuLayers, 0);
  assert.equal(form.botChat.memoryTurns, 8);
  assert.equal(form.botChat.replyDelayMinMs, 3000);
  assert.equal(form.botChat.replyDelayMaxMs, 4000);
  assert.equal(form.botChat.temperature, 0.8);
  assert.equal(form.companion.companionEnabled, true);
  assert.equal(form.companion.companionMaxActive, 50);
  assert.equal(form.companion.companionLevelOffset, 0);
  assert.equal(form.companion.companionAllowedClasses, '7');

  assert.throws(() => serverSettings.settingsFromBody({ ...flatBody, xp: '-1' }), /compris entre/i);
  assert.throws(() => serverSettings.settingsFromBody({ ...flatBody, companionMaxActive: '0' }), /compris entre/i);
  assert.throws(() => serverSettings.settingsFromBody({ ...flatBody, companionLevelOffset: '999' }), /compris entre/i);
  assert.throws(() => serverSettings.settingsFromBody({ ...flatBody, xp: 'abc' }), /nombre/i);
  assert.throws(() => serverSettings.settingsFromBody({ ...flatBody, temperature: '5' }), /compris entre/i);
  assert.throws(() => serverSettings.settingsFromBody({ ...flatBody, replyDelayMinMs: '500' }), /compris entre/i);
  assert.equal(serverSettings.defaults().botChat.model, 'gemma3:1b');
  assert.equal(serverSettings.defaults().botChat.memoryTurns, 8);
  assert.equal(serverSettings.defaults().botChat.replyDelayMinMs, 3000);
  assert.equal(serverSettings.defaults().botChat.replyDelayMaxMs, 4000);
  assert.equal(serverSettings.defaults().botChat.gpuLayers, 0);
  assert.equal(serverSettings.defaults().companion.companionEnabled, true);
  assert.equal(serverSettings.defaults().companion.companionMaxActive, 100);
  assert.equal(serverSettings.defaults().companion.companionLevelOffset, 0);
  assert.equal(serverSettings.defaults().companion.companionAllowedClasses, '7');

  const dir = tempDir();
  const file = path.join(dir, 'server.json');
  fs.writeFileSync(file, JSON.stringify(defaults));
  const store = new serverSettings.ServerSettingsStore(file);
  const saved = await store.save(form);
  assert.ok(saved.updatedAt > 0);
  const loaded = await store.load();
  assert.equal(loaded.rates.xp, 10);
  assert.equal(loaded.rates.prospectThreshold, 0.5);
  assert.ok(fs.existsSync(`${file}.bak`));
});
