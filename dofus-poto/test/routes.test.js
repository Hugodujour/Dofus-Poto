'use strict';

const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('fs');
const os = require('os');
const path = require('path');
const { createApp } = require('../src/app');
const serverSettings = require('../src/server-settings');

function extractCsrf(html) {
  const match = html.match(/name="_csrf" value="([^"]+)"/);
  assert.ok(match, 'CSRF token introuvable');
  return match[1];
}

test('parcours HTTP : login, pages et enregistrement serveur', async () => {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'dofus-poto-routes-'));
  const botsPath = path.join(dir, 'bots.json');
  const serverPath = path.join(dir, 'server.json');
  fs.writeFileSync(
    botsPath,
    JSON.stringify(
      {
        greetingCooldownMinutes: 10,
        greetings: ['Salut #name'],
        phrases: ['Bonjour'],
        incarnamMessages: [],
        bots: [
          { name: 'Toto', enabled: true, breed: 8, sex: 1, level: 12, colors: ['ff0000', '-1', '-1'], mapId: 10286, phrases: ['Hello'] },
        ],
        conversations: [],
        incarnamConversations: [],
        travelEdges: {},
      },
      null,
      2,
    ),
  );
  fs.writeFileSync(serverPath, JSON.stringify(serverSettings.defaults(), null, 2));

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
    const setCookies = typeof res.headers.getSetCookie === 'function'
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
    assert.equal(r.res.status, 200);
    const loginCsrf = extractCsrf(r.text);

    r = await request('/login', {
      method: 'POST',
      headers: { 'content-type': 'application/x-www-form-urlencoded' },
      body: new URLSearchParams({ _csrf: loginCsrf, username: 'admin', password: 'test-pass', next: '/' }).toString(),
    });
    assert.equal(r.res.status, 302);
    assert.equal(r.res.headers.get('location'), '/');

    r = await request('/');
    assert.equal(r.res.status, 200);
    assert.match(r.text, /Tableau de bord/);
    assert.match(r.text, /Toto/);

    r = await request('/bots');
    assert.equal(r.res.status, 200);
    const botsCsrf = extractCsrf(r.text);
    assert.match(r.text, /Toto/);

    r = await request('/bots/new');
    assert.equal(r.res.status, 200);
    assert.match(r.text, /Nouveau bot/);

    r = await request('/conversations');
    assert.equal(r.res.status, 200);
    assert.match(r.text, /Conversations locales/);

    r = await request('/settings');
    assert.equal(r.res.status, 200);
    assert.match(r.text, /Phrases globales/);

    r = await request('/raw');
    assert.equal(r.res.status, 200);
    assert.match(r.text, /Configuration complète/);

    r = await request('/server');
    assert.equal(r.res.status, 200);
    assert.match(r.text, /Rates &amp; économie/);
    const serverCsrf = extractCsrf(r.text);

    const serverBody = new URLSearchParams({
      _csrf: serverCsrf,
      xp: '12',
      drop: '3',
      prospectThreshold: '0',
      kamas: '4',
      job: '5',
      fm: '6',
      honor: '7',
      startLevel: '1',
      startKamas: '0',
      startMessage: 'Bienvenue',
      startMap: '-1',
      startCell: '-1',
      limitByIp: '8',
      timeByTurn: '30',
      maxPets: '0',
      resetLimit: '1',
      autoReboot: '0',
      timeBetweenEvent: '60',
      christmas: '0',
      halloween: '0',
      heroic: '0',
      event: '0',
    });
    r = await request('/server', {
      method: 'POST',
      headers: { 'content-type': 'application/x-www-form-urlencoded' },
      body: serverBody.toString(),
    });
    assert.equal(r.res.status, 302);
    const savedServer = JSON.parse(fs.readFileSync(serverPath, 'utf8'));
    assert.equal(savedServer.rates.xp, 12);
    assert.equal(savedServer.rates.drop, 3);
    assert.equal(savedServer.gameplay.maxPets, false);
    assert.equal(savedServer.gameplay.resetLimit, true);
    assert.ok(savedServer.updatedAt > 0);

    r = await request('/bots', {
      method: 'POST',
      headers: { 'content-type': 'application/x-www-form-urlencoded' },
      body: new URLSearchParams({
        _csrf: botsCsrf,
        originalName: '',
        name: 'NouveauBot',
        enabled: '1',
        breed: '6',
        sex: '1',
        level: '20',
        color0: '-1',
        color1: '-1',
        color2: '-1',
        mapId: '10286',
        cell: '0',
        phrases: 'Test',
        greetings: '',
      }).toString(),
    });
    assert.equal(r.res.status, 302);
    const savedBots = JSON.parse(fs.readFileSync(botsPath, 'utf8'));
    assert.equal(savedBots.bots.length, 2);
    assert.equal(savedBots.bots[1].name, 'NouveauBot');
    assert.ok(fs.existsSync(`${botsPath}.bak`));
  } finally {
    server.close();
  }
});
