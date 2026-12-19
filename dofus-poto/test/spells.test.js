'use strict';

const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('fs');
const os = require('os');
const path = require('path');
const { createApp } = require('../src/app');
const serverSettings = require('../src/server-settings');
const spells = require('../src/spells');

function sampleSpell(overrides = {}) {
  const lvl1 =
    '100;2;6;-1;0;0;1d5+1,100;5;9;-1;0;0;1d5+4, 4, 1, 1, 20, 50, false, true, false, false, 0, 0, 0, 0, PaPa,-1,18; 19; 41; 3; 1, 0, true';
  return {
    id: 1,
    nom: 'Armure Incandescente',
    sprite: 108,
    spriteInfos: '10,1,1',
    lvl1,
    lvl2: lvl1,
    lvl3: lvl1,
    lvl4: lvl1,
    lvl5: '-1',
    lvl6: '-1',
    effectTarget: '4:4',
    type: 1,
    duration: 300,
    invalid_state: '',
    needed_state: '',
    ...overrides,
  };
}

class FakeSpellStore {
  constructor(list) {
    this.spells = new Map(list.map((spell) => [spell.id, { ...spell }]));
  }

  async loadAll() {
    return [...this.spells.values()].map((spell) => ({ ...spell })).sort((a, b) => a.id - b.id);
  }

  async get(id) {
    const spell = this.spells.get(Number(id));
    return spell ? { ...spell } : null;
  }

  async update(spell) {
    if (!this.spells.has(spell.id)) return 0;
    this.spells.set(spell.id, { ...spell });
    return 1;
  }
}

function extractCsrf(html) {
  const match = html.match(/name="_csrf" value="([^"]+)"/);
  assert.ok(match, 'CSRF token introuvable');
  return match[1];
}

function addStructuredLevel(params, level, overrides = {}) {
  const values = {
    pa: '2',
    poMin: '1',
    poMax: '1',
    ccRate: '50',
    ecRate: '100',
    requiredLevel: '0',
    cooldown: '0',
    maxByTurn: '0',
    maxByTarget: '0',
    rangeType: 'CcCc',
    hidden11: '0',
    hidden16: '-1',
    hidden17: '18; 19; 3; 1; 41',
    ...overrides,
  };
  params.set(`lvl${level}_mode`, 'structured');
  for (const [key, value] of Object.entries(values)) params.set(`lvl${level}_${key}`, String(value));
  for (const flag of ['line', 'los', 'emptyCell', 'modifPO', 'ecEndTurn']) {
    if (overrides[flag]) params.set(`lvl${level}_${flag}`, '1');
  }
  for (const [kind, prefix] of [['effects', 'eff'], ['ccEffects', 'cc']]) {
    const list = overrides[kind] || [];
    for (const effect of list) {
      params.append(`lvl${level}_${prefix}_id`, String(effect.id));
      for (const field of ['v1', 'v2', 'v3', 'turns', 'chance', 'jet']) {
        params.append(`lvl${level}_${prefix}_${field}`, String(effect[field] ?? ''));
      }
    }
  }
  return params;
}

test('classement des sorts par classe et icônes', () => {
  assert.equal(spells.classInfoForId(1).key, 'feca');
  assert.equal(spells.classInfoForId(20).key, 'feca');
  assert.equal(spells.classInfoForId(21).key, 'osamodas');
  assert.equal(spells.classInfoForId(160).key, 'iop');
  assert.equal(spells.classInfoForId(431).key, 'sacrieur');
  assert.equal(spells.classInfoForId(450).key, 'sacrieur');
  assert.equal(spells.classInfoForId(686).key, 'pandawa');
  assert.equal(spells.classInfoForId(705).key, 'pandawa');
  assert.equal(spells.classInfoForId(0).key, 'common');
  assert.equal(spells.classInfoForId(201).key, 'autres');
  assert.equal(spells.classInfoForId(686).name, 'Pandawa');

  assert.equal(spells.spellIconUrl(1), '/static/img/spells/1.png');
  assert.equal(spells.spellIconUrl(3), '/static/img/spells/3.png');
  assert.equal(spells.spellIconUrl(203), '/static/img/spells/default.png');

  const list = [
    sampleSpell({ id: 1 }),
    sampleSpell({ id: 160, nom: 'Épée de Iop' }),
    sampleSpell({ id: 686, nom: 'Picole' }),
    sampleSpell({ id: 0, nom: 'Coup de Poing' }),
    sampleSpell({ id: 201, nom: 'Béco du Tofu' }),
  ];
  const counts = spells.buildTabCounts(list);
  assert.equal(counts.all, 5);
  assert.equal(counts.feca, 1);
  assert.equal(counts.iop, 1);
  assert.equal(counts.pandawa, 1);
  assert.equal(counts.common, 1);
  assert.equal(counts.autres, 1);

  const groups = spells.groupSpells(list, { openOthers: true });
  assert.deepEqual(
    groups.map((group) => group.key),
    ['feca', 'iop', 'pandawa', 'common', 'autres'],
  );
  assert.equal(groups.find((group) => group.key === 'autres').open, true);
  assert.equal(groups[0].spells[0].icon, '/static/img/spells/1.png');

  const filtered = spells.filterSpells(list, { q: 'epee', classKey: 'all' });
  assert.deepEqual(filtered.map((spell) => spell.id), [160]);
  const byId = spells.filterSpells(list, { q: '686', classKey: 'all' });
  assert.deepEqual(byId.map((spell) => spell.id), [686]);
});

test('validation et mise à jour d’un sort', () => {
  const existing = sampleSpell();
  const valid = spells.spellFromBody(
    {
      nom: '  Armure test  ',
      sprite: '109',
      spriteInfos: '10,1,1',
      lvl1: existing.lvl1,
      lvl2: existing.lvl2,
      lvl3: existing.lvl3,
      lvl4: existing.lvl4,
      lvl5: '',
      lvl6: '-1',
      effectTarget: '4:4',
      type: '1',
      duration: '300',
      invalid_state: '',
      needed_state: '7',
    },
    existing,
  );
  assert.equal(valid.nom, 'Armure test');
  assert.equal(valid.sprite, 109);
  assert.equal(valid.lvl5, '-1');
  assert.equal(valid.needed_state, '7');

  assert.throws(
    () => spells.spellFromBody({ ...spells.formFromSpell(existing), nom: 'x'.repeat(101) }, existing),
    /Nom/,
  );
  assert.throws(
    () =>
      spells.spellFromBody(
        {
          ...spells.formFromSpell(existing),
          lvl1: 'trop court',
        },
        existing,
      ),
    /Niveau 1/,
  );
  assert.throws(
    () =>
      spells.spellFromBody(
        {
          ...spells.formFromSpell(existing),
          effectTarget: 'abc',
        },
        existing,
      ),
    /Cibles/,
  );
  assert.throws(
    () =>
      spells.spellFromBody(
        {
          ...spells.formFromSpell(existing),
          duration: '-1',
        },
        existing,
      ),
    /Durée/,
  );
});

test('parcours HTTP : liste des sorts, édition et erreur de validation', async () => {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'dofus-poto-spells-'));
  const botsPath = path.join(dir, 'bots.json');
  const serverPath = path.join(dir, 'server.json');
  fs.writeFileSync(
    botsPath,
    JSON.stringify(
      {
        greetingCooldownMinutes: 10,
        greetings: [],
        phrases: [],
        incarnamMessages: [],
        bots: [],
        conversations: [],
        incarnamConversations: [],
        travelEdges: {},
      },
      null,
      2,
    ),
  );
  fs.writeFileSync(serverPath, JSON.stringify(serverSettings.defaults(), null, 2));

  const fakeStore = new FakeSpellStore([
    sampleSpell({ id: 1 }),
    sampleSpell({ id: 3, nom: 'Attaque Naturelle' }),
    sampleSpell({ id: 201, nom: 'Béco du Tofu' }),
  ]);

  const app = createApp({
    config: {
      port: 0,
      configPath: botsPath,
      serverConfigPath: serverPath,
      adminUser: 'admin',
      adminPassword: 'test-pass',
      isDefaultPassword: false,
      sessionSecret: 'test-secret',
      nodeEnv: 'test',
    },
    spellStore: fakeStore,
  });
  const server = await new Promise((resolve) => {
    const s = app.listen(0, '127.0.0.1', () => resolve(s));
  });
  const base = `http://127.0.0.1:${server.address().port}`;
  const cookies = new Map();

  async function request(urlPath, options = {}) {
    const headers = { ...(options.headers || {}) };
    if (cookies.size) {
      headers.cookie = [...cookies.entries()].map(([k, v]) => `${k}=${v}`).join('; ');
    }
    const res = await fetch(base + urlPath, { ...options, headers, redirect: 'manual' });
    const setCookies =
      typeof res.headers.getSetCookie === 'function'
        ? res.headers.getSetCookie()
        : [res.headers.get('set-cookie')].filter(Boolean);
    for (const raw of setCookies) {
      const pair = raw.split(';')[0];
      const eq = pair.indexOf('=');
      if (eq > 0) cookies.set(pair.slice(0, eq), pair.slice(eq + 1));
    }
    const text = await res.text();
    return { res, text };
  }

  try {
    let r = await request('/login');
    const loginCsrf = extractCsrf(r.text);
    r = await request('/login', {
      method: 'POST',
      headers: { 'content-type': 'application/x-www-form-urlencoded' },
      body: new URLSearchParams({ _csrf: loginCsrf, username: 'admin', password: 'test-pass', next: '/' }).toString(),
    });
    assert.equal(r.res.status, 302);

    r = await request('/spells');
    assert.equal(r.res.status, 200);
    assert.match(r.text, /Féca/);
    assert.match(r.text, /Armure Incandescente/);
    assert.match(r.text, /\/static\/img\/spells\/1\.png/);
    assert.match(r.text, /Béco du Tofu/);
    assert.match(r.text, /Autres sorts/);

    r = await request('/spells?class=pandawa');
    assert.equal(r.res.status, 200);
    assert.match(r.text, /Aucun sort trouvé/);

    r = await request('/spells/1/edit');
    assert.equal(r.res.status, 200);
    assert.match(r.text, /Armure Incandescente/);
    assert.match(r.text, /name="lvl1_mode" value="structured"/);
    assert.match(r.text, /Coût en PA/);
    assert.match(r.text, /Dégâts Feu/);
    assert.doesNotMatch(r.text, /name="lvl1"/);
    const csrf = extractCsrf(r.text);

    const structuredBody = new URLSearchParams({
      _csrf: csrf,
      nom: 'Armure modifiée',
      sprite: '109',
      spriteInfos: '10,1,1',
      effectTarget: '4:4',
      type: '1',
      duration: '300',
      invalid_state: '',
      needed_state: '',
    });
    addStructuredLevel(structuredBody, 1, {
      pa: '3',
      poMin: '1',
      poMax: '4',
      ccRate: '25',
      ecRate: '50',
      requiredLevel: '2',
      cooldown: '1',
      line: true,
      effects: [{ id: 265, v1: 12, v2: -1, v3: -1, turns: 3, chance: 0, jet: '0d0+12' }],
      ccEffects: [{ id: 265, v1: 15, v2: -1, v3: -1, turns: 3, chance: 0, jet: '0d0+15' }],
    });
    for (const level of [2, 3, 4]) addStructuredLevel(structuredBody, level);
    for (const level of [5, 6]) structuredBody.set(`lvl${level}_mode`, 'absent');
    r = await request('/spells/1', {
      method: 'POST',
      headers: { 'content-type': 'application/x-www-form-urlencoded' },
      body: structuredBody.toString(),
    });
    assert.equal(r.res.status, 302);
    const saved = await fakeStore.get(1);
    assert.equal(saved.nom, 'Armure modifiée');
    assert.equal(saved.sprite, 109);
    const savedParts = saved.lvl1.split(',').map((part) => part.trim());
    assert.equal(savedParts.length, 20);
    assert.equal(savedParts[0], '265;12;-1;-1;3;0;0d0+12');
    assert.equal(savedParts[1], '265;15;-1;-1;3;0;0d0+15');
    // Le serveur ne trim pas les effets : pas d'espace entre les deux chaînes.
    assert.equal(saved.lvl1.split(',')[1], '265;15;-1;-1;3;0;0d0+15');
    assert.equal(savedParts[2], '3');
    assert.equal(savedParts[4], '4');
    assert.equal(savedParts[5], '25');
    assert.equal(savedParts[7], 'true');
    assert.equal(savedParts[18], '2');
    assert.equal(savedParts[19], 'false');
    assert.match(saved.lvl2, /^-1,-1, 2, 1, 1, 50, 100, false, false, false, false, 0, 0, 0, 0, CcCc, -1, 18; 19; 3; 1; 41, 0, false$/);
    assert.equal(saved.lvl5, '-1');

    const triggerPath = path.join(dir, 'spells-reload.json');
    assert.ok(fs.existsSync(triggerPath), 'fichier sentinelle de rechargement des sorts attendu');
    const firstTrigger = JSON.parse(fs.readFileSync(triggerPath, 'utf8'));
    assert.ok(firstTrigger.requestedAt > 0);
    assert.ok(firstTrigger.nonce);

    // Format brut : un espace après la virgule des effets ne doit pas être conservé.
    const rawBody = {
      ...spells.formFromSpell(saved),
      lvl1_mode: 'raw',
      lvl1_raw:
        '97;5;9;-1;0;0;1d5+4, 97;7;11;-1;0;0;1d5+6, 5, 1, 2, 40, 100, false, true, false, false, 0, 0, 0, 0, PaPa,-1,18; 19; 3; 1; 41, 1, false',
    };
    const normalized = spells.spellFromBody(rawBody, saved);
    assert.equal(normalized.lvl1.split(',')[1], '97;7;11;-1;0;0;1d5+6');
    assert.equal(normalized.lvl1.split(',').length, 20);

    const badBody = new URLSearchParams({
      _csrf: csrf,
      nom: 'Test',
      sprite: '108',
      spriteInfos: '10,1,1',
      effectTarget: '4:4',
      type: '1',
      duration: '300',
      invalid_state: '',
      needed_state: '',
    });
    addStructuredLevel(badBody, 1, {
      effects: [{ id: 265, v1: 'pas-un-nombre', v2: -1, v3: -1, turns: 4, chance: 0, jet: '0d0+7' }],
    });
    for (const level of [2, 3, 4]) addStructuredLevel(badBody, level);
    for (const level of [5, 6]) badBody.set(`lvl${level}_mode`, 'absent');
    r = await request('/spells/1', {
      method: 'POST',
      headers: { 'content-type': 'application/x-www-form-urlencoded' },
      body: badBody.toString(),
    });
    assert.equal(r.res.status, 422);
    assert.match(r.text, /Niveau 1/);
    assert.match(r.text, /pas-un-nombre/);
    assert.equal((await fakeStore.get(1)).nom, 'Armure modifiée');

    r = await request('/reload', {
      method: 'POST',
      headers: { 'content-type': 'application/x-www-form-urlencoded' },
      body: new URLSearchParams({ _csrf: csrf, returnTo: '/spells' }).toString(),
    });
    assert.equal(r.res.status, 302);
    const secondTrigger = JSON.parse(fs.readFileSync(triggerPath, 'utf8'));
    assert.notEqual(secondTrigger.nonce, firstTrigger.nonce);
  } finally {
    server.close();
  }
});
