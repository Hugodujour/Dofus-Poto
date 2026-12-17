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
  };
  const form = serverSettings.settingsFromBody(flatBody);
  assert.equal(form.rates.xp, 10);
  assert.equal(form.rates.prospectThreshold, 0.5);
  assert.equal(form.character.startMessage, 'Bienvenue !');
  assert.equal(form.gameplay.maxPets, true);
  assert.equal(form.gameplay.resetLimit, true);
  assert.equal(form.gameplay.autoReboot, false);
  assert.equal(form.modes.halloween, true);

  assert.throws(() => serverSettings.settingsFromBody({ ...flatBody, xp: '-1' }), /compris entre/i);
  assert.throws(() => serverSettings.settingsFromBody({ ...flatBody, xp: 'abc' }), /nombre/i);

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
