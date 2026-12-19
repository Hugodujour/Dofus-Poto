'use strict';

const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('fs');
const os = require('os');
const path = require('path');
const { createApp } = require('../src/app');
const serverSettings = require('../src/server-settings');
const spellLang = require('../src/spell-lang');

const PRESSION_LVL1 =
  '97;5;9;-1;0;0;1d5+4,97;7;11;-1;0;0;1d5+6, 3, 1, 10, 40, 100, false, true, false, false, 0, 0, 0, 0, PaPa, -1, 18; 19; 3; 1; 41, 1, false';

test('génération de l’objet sort pour le client Dofus', () => {
  const meta = spellLang.loadBaseline()['141'];
  assert.ok(meta, 'métadonnées du sort Pression attendues');
  const row = {
    id: 141,
    nom: 'Pression',
    lvl1: PRESSION_LVL1,
    lvl2: '-1',
    lvl3: '-1',
    lvl4: '-1',
    lvl5: '-1',
    lvl6: '-1',
    needed_state: '',
  };
  const spell = spellLang.buildClientSpell(row, meta);
  assert.ok(spell);
  assert.equal(spell.n, 'Pression');
  assert.equal(spell.d, meta.d);
  assert.equal(spell.b, 8);
  assert.ok(spell.l1);
  assert.equal(spell.l1[2], 3);
  assert.equal(spell.l1[3], 1);
  assert.equal(spell.l1[4], 10);
  assert.deepEqual(spell.l1[0], [[97, 5, 9, null, 0, 0, '', '1d5+4']]);
  assert.deepEqual(spell.l1[1], [[97, 7, 11, null, 0, 0, '', '1d5+6']]);
  assert.deepEqual(spell.l1[16], []);
  assert.deepEqual(spell.l1[17], [1, 3, 18, 19, 41]);
  assert.equal(spell.l1[18], 1);
  assert.equal(spell.l1[19], false);
  assert.equal(spell.l1[20], 701);
  assert.equal(spell.l2, undefined);

  const { script, count } = spellLang.buildOverrideScript([row], 123456);
  assert.equal(count, 1);
  assert.ok(script.length > 50);
});

test('route publique versions_fr.txt avec version dynamique', async () => {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'dofus-poto-lang-'));
  const botsPath = path.join(dir, 'bots.json');
  const serverPath = path.join(dir, 'server.json');
  const versionsPath = path.join(dir, 'versions_fr.txt');
  fs.writeFileSync(
    botsPath,
    JSON.stringify({
      greetingCooldownMinutes: 10,
      greetings: [],
      phrases: [],
      incarnamMessages: [],
      bots: [],
      conversations: [],
      incarnamConversations: [],
      travelEdges: {},
    }),
  );
  fs.writeFileSync(serverPath, JSON.stringify(serverSettings.defaults(), null, 2));
  fs.writeFileSync(versionsPath, '&f=items,fr,1168|spells,fr,1162|npc,fr,1162|');

  const app = createApp({
    config: {
      port: 0,
      configPath: botsPath,
      serverConfigPath: serverPath,
      versionsFrPath: versionsPath,
      langDir: dir,
      adminUser: 'admin',
      adminPassword: 'test-pass',
      isDefaultPassword: false,
      sessionSecret: 'test-secret',
      nodeEnv: 'test',
    },
    spellStore: { loadAll: async () => [], get: async () => null, update: async () => 1 },
  });
  const server = await new Promise((resolve) => {
    const s = app.listen(0, '127.0.0.1', () => resolve(s));
  });
  try {
    const res = await fetch(`http://127.0.0.1:${server.address().port}/lang/versions_fr.txt`);
    assert.equal(res.status, 200);
    const text = await res.text();
    assert.match(text, /spells,fr,\d{10,}/);
    assert.doesNotMatch(text, /spells,fr,1162/);
    assert.match(text, /items,fr,1168/);
  } finally {
    server.close();
  }
});
