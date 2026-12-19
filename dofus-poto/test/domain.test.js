'use strict';

const test = require('node:test');
const assert = require('node:assert/strict');
const domain = require('../src/domain');

function baseConfig() {
  return {
    greetingCooldownMinutes: 10,
    greetings: [],
    phrases: [],
    incarnamMessages: [],
    bots: [
      { name: 'Toto', enabled: true, breed: 8, sex: 1, level: 12, colors: ['-1', '-1', '-1'], mapId: 10286 },
      { name: 'Picsou', enabled: true, breed: 3, sex: 0, level: 20, colors: ['-1', '-1', '-1'], mapId: 10286 },
    ],
    conversations: [
      {
        id: 'scene-1',
        cast: ['Toto', 'Picsou'],
        cooldownSeconds: 120,
        lines: [
          { from: 'Toto', text: 'Salut', delayMs: 0 },
          { from: 'Picsou', text: 'Coucou', delayMs: 2000 },
        ],
      },
    ],
    incarnamConversations: [],
    travelEdges: {},
  };
}

test('saveBot cree un bot statique valide', () => {
  const config = baseConfig();
  const result = domain.saveBot(
    config,
    {
      name: 'Nouveau',
      enabled: '1',
      breed: '6',
      sex: '0',
      level: '15',
      color0: 'ff00aa',
      color1: '-1',
      color2: '',
      mapId: '10286',
      cell: '123',
      phrases: 'Salut\n\nHello',
      greetings: 'Bienvenue #name',
    },
    '',
  );
  assert.equal(result.isNew, true);
  const bot = config.bots.find((b) => b.name === 'Nouveau');
  assert.ok(bot);
  assert.equal(bot.breed, 6);
  assert.equal(bot.cell, 123);
  assert.deepEqual(bot.colors, ['ff00aa', '-1', '-1']);
  assert.deepEqual(bot.phrases, ['Salut', 'Hello']);
  assert.deepEqual(bot.greetings, ['Bienvenue #name']);
});

test('saveBot valide un voyageur et ses champs convoi', () => {
  const config = baseConfig();
  domain.saveBot(
    config,
    {
      name: 'Convoi',
      enabled: '1',
      breed: '1',
      sex: '1',
      level: '30',
      color0: '-1',
      color1: '-1',
      color2: '-1',
      traveler: '1',
      route: '10286, 10287, 10288',
      cellTraveler: '200',
      teleport_back: '1',
      return_cell: '150',
      dwell_min: '5000',
      dwell_max: '1000',
      start_index: '2',
    },
    '',
  );
  const bot = config.bots.find((b) => b.name === 'Convoi');
  assert.equal(bot.traveler, true);
  assert.deepEqual(bot.route, [10286, 10287, 10288]);
  assert.equal(bot.teleportBack, true);
  assert.equal(bot.cell, 200);
  assert.equal(bot.returnCell, 150);
  assert.equal(bot.dwellMinMs, 5000);
  assert.equal(bot.dwellMaxMs, 5000);
  assert.equal(bot.startIndex, 2);
});

test('saveBot refuse les doublons et les valeurs invalides', () => {
  const config = baseConfig();
  assert.throws(() => domain.saveBot(config, { name: 'toto', breed: '1', sex: '0', level: '1', mapId: '1' }), /déjà/);
  assert.throws(() => domain.saveBot(config, { name: 'X', breed: '99', sex: '0', level: '1', mapId: '1' }), /Classe/);
  assert.throws(() => domain.saveBot(config, { name: 'X', breed: '1', sex: '0', level: '1', mapId: '1', color0: 'zzz' }), /Couleur/);
  assert.throws(
    () => domain.saveBot(config, { name: 'X', breed: '1', sex: '0', level: '1', traveler: '1', route: '10286' }),
    /route/,
  );
});

test('saveBot enregistre les reglages IA et preserve les drapeaux de recolte', () => {
  const config = baseConfig();
  config.bots.push({
    name: 'Ferme',
    enabled: true,
    breed: 3,
    sex: 0,
    level: 5,
    colors: ['-1', '-1', '-1'],
    mapId: 10286,
    cell: 10,
    farmer: true,
    fisher: true,
    fishingCell: 55,
    silent: true,
    mobFighter: true,
  });
  domain.saveBot(
    config,
    {
      name: 'Ferme',
      enabled: '1',
      breed: '3',
      sex: '0',
      level: '5',
      color0: '-1',
      color1: '-1',
      color2: '-1',
      mapId: '10286',
      cell: '10',
      phrases: 'Bonjour',
      greetings: '',
      aiEnabled: '1',
      aiPrompt: '  Tu parles comme un vieux paysan.  ',
    },
    'Ferme',
  );
  const bot = config.bots.find((b) => b.name === 'Ferme');
  assert.equal(bot.aiEnabled, true);
  assert.equal(bot.aiPrompt, 'Tu parles comme un vieux paysan.');
  assert.equal(bot.farmer, true);
  assert.equal(bot.fisher, true);
  assert.equal(bot.fishingCell, 55);
  assert.equal(bot.silent, true);
  assert.equal(bot.mobFighter, true);
  assert.equal(domain.botTypeLabel({ mobFighter: true }), 'Combattant');

  assert.equal(domain.botFormFromBot({}).aiEnabled, true);
  domain.saveBot(config, { name: 'SansIA', enabled: '1', breed: '1', sex: '0', level: '1', mapId: '1' }, '');
  assert.equal(config.bots.find((b) => b.name === 'SansIA').aiEnabled, false);
  assert.throws(
    () => domain.saveBot(config, { name: 'TropLong', enabled: '1', breed: '1', sex: '0', level: '1', mapId: '1', aiPrompt: 'x'.repeat(501) }, ''),
    /500/,
  );
});

test('renommer un bot met a jour les conversations', () => {
  const config = baseConfig();
  domain.saveBot(
    config,
    { name: 'Toto2', enabled: '1', breed: '8', sex: '1', level: '12', color0: '-1', color1: '-1', color2: '-1', mapId: '10286' },
    'Toto',
  );
  assert.deepEqual(config.conversations[0].cast, ['Toto2', 'Picsou']);
  assert.equal(config.conversations[0].lines[0].from, 'Toto2');
});

test('supprimer un bot nettoie les conversations', () => {
  const config = baseConfig();
  domain.deleteBot(config, 'Picsou');
  assert.equal(config.bots.some((b) => b.name === 'Picsou'), false);
  assert.deepEqual(config.conversations[0].cast, ['Toto']);
  assert.deepEqual(config.conversations[0].lines.map((l) => l.from), ['Toto']);

  const removed = domain.deleteBot(config, 'Toto');
  assert.equal(removed.removedConversations, 1);
  assert.equal(config.conversations.length, 0);
});

test('toggleBot change enabled en respectant le defaut', () => {
  const config = baseConfig();
  delete config.bots[0].enabled;
  assert.equal(domain.isBotEnabled(config.bots[0]), true);
  const res = domain.toggleBot(config, 'Toto');
  assert.equal(res.enabled, false);
  assert.equal(config.bots[0].enabled, false);
});

test('saveConversation valide casting, lignes et doublons', () => {
  const config = baseConfig();
  domain.saveConversation(config, {
    kind: 'incarnam',
    index: '-1',
    id: 'nouvelle-scene',
    enabled: '1',
    cooldown: '10',
    cast: 'Toto, Picsou',
    lines_text: 'Toto|0|Salut|avec pipe\nPicsou|Coucou',
  });
  const conv = config.incarnamConversations[0];
  assert.equal(conv.cooldownSeconds, 20);
  assert.equal(conv.lines[0].text, 'Salut|avec pipe');
  assert.equal(conv.lines[1].delayMs, 2400);
  assert.equal(conv.enabled, true);

  assert.throws(
    () => domain.saveConversation(config, { kind: 'incarnam', index: '-1', id: 'nouvelle-scene', cast: 'Toto', lines_text: 'Toto|0|Salut' }),
    /déjà/,
  );
  assert.throws(
    () => domain.saveConversation(config, { kind: 'local', index: '-1', id: 'bad-cast', cast: 'Inconnu', lines_text: 'Inconnu|0|Salut' }),
    /inconnu/i,
  );
  assert.throws(
    () => domain.saveConversation(config, { kind: 'local', index: '-1', id: 'bad-line', cast: 'Toto', lines_text: 'Picsou|0|Salut' }),
    /casting/,
  );
});

test('saveSettings et applyRawJson valident les donnees', () => {
  const config = baseConfig();
  domain.saveSettings(config, {
    greetingCooldownMinutes: '15',
    phrases: 'A\nB',
    incarnamMessages: 'C',
    greetings: 'Salut #name',
  });
  assert.equal(config.greetingCooldownMinutes, 15);
  assert.deepEqual(config.phrases, ['A', 'B']);
  assert.throws(() => domain.saveSettings(config, { greetingCooldownMinutes: '9999' }), /1440/);

  const parsed = domain.applyRawJson(JSON.stringify(config));
  assert.equal(parsed.greetingCooldownMinutes, 15);
  assert.throws(() => domain.applyRawJson('{bad'), /JSON invalide/);
  assert.throws(() => domain.applyRawJson('{"bots":{}}'), /tableau/);
});
