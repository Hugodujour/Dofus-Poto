'use strict';

const path = require('path');
const crypto = require('crypto');
const fsp = require('fs').promises;
const express = require('express');
const helmet = require('helmet');
const cookieSession = require('cookie-session');
const { BotStore } = require('./bot-store');
const serverSettings = require('./server-settings');
const botChat = require('./bot-chat');
const { SpellStore } = require('./spell-store');
const spells = require('./spells');
const spellLang = require('./spell-lang');
const { MapService } = require('./map-service');
const domain = require('./domain');
const { loadConfig } = require('./config');

function safeEqual(a, b) {
  const hashA = crypto.createHash('sha256').update(String(a ?? '')).digest();
  const hashB = crypto.createHash('sha256').update(String(b ?? '')).digest();
  return crypto.timingSafeEqual(hashA, hashB);
}

function safeLocalPath(value, fallback = '/') {
  const pathValue = String(value || '');
  return pathValue.startsWith('/') && !pathValue.startsWith('//') ? pathValue : fallback;
}

function createApp(options = {}) {
  const config = options.config || loadConfig();
  const store = options.store || new BotStore(config.configPath);
  const serverStore = options.serverStore || new serverSettings.ServerSettingsStore(config.serverConfigPath);
  const spellStore = options.spellStore || new SpellStore(config.db);
  const mapService = options.mapService || new MapService(config);
  const spellReloadPath = config.spellReloadPath || path.join(path.dirname(config.serverConfigPath || '.'), 'spells-reload.json');
  const hdvReseedPath = config.hdvReseedPath || path.join(path.dirname(config.serverConfigPath || '.'), 'hdv-reseed.json');
  const spellsLangVersionPath =
    config.spellsLangVersionPath || path.join(path.dirname(config.serverConfigPath || '.'), 'spells-lang-version.txt');
  const langDir = config.langDir || path.resolve(__dirname, '..', '..', 'starloco-docker', 'web', 'public', 'lang');
  const versionsFrPath = config.versionsFrPath || path.join(langDir, 'versions_fr.txt');
  const spellsSwfTemplatePath =
    config.spellsSwfTemplatePath || path.join(langDir, 'swf', 'spells_fr_1162.swf');
  const app = express();
  const fetchImpl = options.fetchImpl || ((...args) => fetch(...args));
  let spellLangVersionCache = null;
  let spellLangSwfCache = null;

  // Fichier sentinelle surveillé par le serveur de jeu : recharge les sorts et/ou
  // affiche un message rouge aux joueurs connectés.
  async function notifyGame(message = '', reloadSpells = true) {
    const payload = `${JSON.stringify({
      requestedAt: Date.now(),
      nonce: crypto.randomBytes(6).toString('hex'),
      reloadSpells: Boolean(reloadSpells),
      message: String(message || ''),
    })}\n`;
    const tmp = `${spellReloadPath}.tmp-${process.pid}-${crypto.randomBytes(4).toString('hex')}`;
    await fsp.mkdir(path.dirname(spellReloadPath), { recursive: true });
    try {
      await fsp.writeFile(tmp, payload, { mode: 0o644 });
      try {
        await fsp.rename(tmp, spellReloadPath);
      } catch (renameErr) {
        await fsp.writeFile(spellReloadPath, payload, { mode: 0o644 });
        await fsp.unlink(tmp).catch(() => {});
      }
    } catch (err) {
      await fsp.unlink(tmp).catch(() => {});
      throw err;
    }
  }

  async function notifyGameSafe(req, message, reloadSpells = false) {
    try {
      await notifyGame(message, reloadSpells);
    } catch (err) {
      console.warn('[dofus-poto] impossible de prévenir le serveur de jeu :', err.message);
      setFlash(req, 'warn', "La modification est enregistrée, mais le serveur de jeu n'a pas pu être prévenu.");
    }
  }

  // Fichier sentinelle surveille par HdvShop : recree tout le stock des HDV.
  async function notifyHdvReseed() {
    const payload = `${JSON.stringify({
      requestedAt: Date.now(),
      nonce: crypto.randomBytes(6).toString('hex'),
    })}\n`;
    const tmp = `${hdvReseedPath}.tmp-${process.pid}-${crypto.randomBytes(4).toString('hex')}`;
    await fsp.mkdir(path.dirname(hdvReseedPath), { recursive: true });
    try {
      await fsp.writeFile(tmp, payload, { mode: 0o644 });
      try {
        await fsp.rename(tmp, hdvReseedPath);
      } catch (renameErr) {
        await fsp.writeFile(hdvReseedPath, payload, { mode: 0o644 });
        await fsp.unlink(tmp).catch(() => {});
      }
    } catch (err) {
      await fsp.unlink(tmp).catch(() => {});
      throw err;
    }
  }

  async function getSpellLangVersion() {
    if (spellLangVersionCache !== null) return spellLangVersionCache;
    let version = null;
    try {
      const raw = (await fsp.readFile(spellsLangVersionPath, 'utf8')).trim();
      if (/^\d+$/.test(raw)) version = Number.parseInt(raw, 10);
    } catch (err) {
      // fichier absent ou illisible : on génère une version
    }
    if (version === null) {
      version = Math.floor(Date.now() / 1000);
      spellLangVersionCache = version;
      try {
        await fsp.mkdir(path.dirname(spellsLangVersionPath), { recursive: true });
        await fsp.writeFile(spellsLangVersionPath, `${version}\n`, { mode: 0o644 });
      } catch (err) {
        console.warn('[dofus-poto] impossible de sauvegarder la version des sorts :', err.message);
      }
    } else {
      spellLangVersionCache = version;
    }
    return spellLangVersionCache;
  }

  async function bumpSpellLangVersion() {
    const previous = await getSpellLangVersion();
    let next = Math.floor(Date.now() / 1000);
    if (next <= previous) next = previous + 1;
    spellLangVersionCache = next;
    spellLangSwfCache = null;
    try {
      await fsp.mkdir(path.dirname(spellsLangVersionPath), { recursive: true });
      await fsp.writeFile(spellsLangVersionPath, `${next}\n`, { mode: 0o644 });
    } catch (err) {
      console.warn('[dofus-poto] impossible de sauvegarder la version des sorts :', err.message);
    }
    return next;
  }

  app.set('view engine', 'ejs');
  app.set('views', path.join(__dirname, '..', 'views'));
  app.disable('x-powered-by');

  app.use(
    helmet({
      contentSecurityPolicy: {
        directives: {
          defaultSrc: ["'self'"],
          styleSrc: ["'self'", "'unsafe-inline'"],
          scriptSrc: ["'self'"],
          imgSrc: ["'self'", 'data:'],
          objectSrc: ["'none'"],
          baseUri: ["'self'"],
          formAction: ["'self'"],
        },
      },
    }),
  );
  app.use(express.urlencoded({ extended: false, limit: '4mb', parameterLimit: 10000 }));
  app.use('/static', express.static(path.join(__dirname, '..', 'public'), { maxAge: config.nodeEnv === 'production' ? '1h' : 0 }));
  app.use(
    cookieSession({
      name: 'incarnam_admin',
      keys: [config.sessionSecret],
      maxAge: 12 * 60 * 60 * 1000,
      httpOnly: true,
      sameSite: 'lax',
      secure: false,
    }),
  );

  app.use((req, res, next) => {
    if (!req.session.csrf) {
      req.session.csrf = crypto.randomBytes(24).toString('hex');
    }
    res.locals.csrf = req.session.csrf;
    res.locals.currentUser = req.session.user || null;
    res.locals.currentPath = req.path;
    res.locals.currentUrl = req.originalUrl;
    res.locals.flashes = Array.isArray(req.session.flashes) ? req.session.flashes : [];
    if (req.session.flashes) delete req.session.flashes;
    res.locals.isDefaultPassword = config.isDefaultPassword;
    res.locals.helpers = domain;
    res.locals.adminUser = config.adminUser;
    next();
  });

  // Protection CSRF pour toutes les requêtes mutantes.
  app.use((req, res, next) => {
    if (req.method !== 'POST') return next();
    const token = req.body && req.body._csrf;
    if (!token || !req.session.csrf || !safeEqual(token, req.session.csrf)) {
      return res.status(403).render('error', {
        title: 'Requête refusée',
        page: '',
        code: 403,
        message: 'Jeton de sécurité invalide. Rechargez la page et réessayez.',
      });
    }
    next();
  });

  function setFlash(req, type, message) {
    if (!Array.isArray(req.session.flashes)) req.session.flashes = [];
    req.session.flashes.push({ type, message });
  }

  function requireAuth(req, res, next) {
    if (!req.session.user) {
      return res.redirect(`/login?next=${encodeURIComponent(req.originalUrl)}`);
    }
    res.set('Cache-Control', 'no-store');
    next();
  }

  const asyncHandler = (fn) => (req, res, next) => Promise.resolve(fn(req, res, next)).catch(next);

  // ------------------------------------------------------------------
  // Données de langue du client Dofus (sorts patchés depuis la base)
  // ------------------------------------------------------------------

  app.get(
    '/lang/versions_fr.txt',
    asyncHandler(async (req, res) => {
      const version = await getSpellLangVersion();
      let text = '';
      try {
        text = await fsp.readFile(versionsFrPath, 'utf8');
      } catch (err) {
        console.warn('[dofus-poto] versions_fr.txt introuvable :', err.message);
      }
      text = text.replace(/(^|\|)spells,fr,\d+/, `$1spells,fr,${version}`);
      res.set('Cache-Control', 'no-store');
      res.type('text/plain; charset=utf-8').send(text);
    }),
  );

  app.get(
    /^\/lang\/swf\/spells_fr_(\d+)\.swf$/,
    asyncHandler(async (req, res) => {
      const version = String(req.params[0]);
      let swf;
      if (spellLangSwfCache && spellLangSwfCache.version === version) {
        swf = spellLangSwfCache.buffer;
      } else {
        const rows = await spellStore.loadAll();
        const built = spellLang.buildPatchedSpellSwf(rows, spellsSwfTemplatePath, Number(version));
        swf = built.swf;
        spellLangSwfCache = { version, buffer: swf };
      }
      res.set('Cache-Control', 'no-store');
      res.type('application/x-shockwave-flash').send(swf);
    }),
  );

  // ------------------------------------------------------------------
  // Santé / authentification
  // ------------------------------------------------------------------

  app.get(
    '/health',
    asyncHandler(async (req, res) => {
      try {
        const data = await store.load();
        res.json({ status: 'ok', bots: data.bots.length });
      } catch (err) {
        res.status(503).json({ status: 'error', message: err.message });
      }
    }),
  );

  app.get('/login', (req, res) => {
    if (req.session.user) return res.redirect('/');
    res.render('login', {
      title: 'Connexion',
      page: 'login',
      next: safeLocalPath(req.query.next, '/'),
      error: null,
      username: '',
      loggedOut: req.query.logout === '1',
    });
  });

  app.post('/login', (req, res) => {
    const username = String(req.body.username ?? '').trim();
    const password = String(req.body.password ?? '');
    const nextPath = safeLocalPath(req.body.next, '/');
    const ok = safeEqual(username, config.adminUser) && safeEqual(password, config.adminPassword);
    if (!ok) {
      return res.status(401).render('login', {
        title: 'Connexion',
        page: 'login',
        next: nextPath,
        error: 'Identifiants invalides.',
        username,
        loggedOut: false,
      });
    }
    req.session.user = { username: config.adminUser };
    req.session.csrf = crypto.randomBytes(24).toString('hex');
    setFlash(req, 'success', 'Connexion réussie.');
    res.redirect(nextPath);
  });

  app.post('/logout', requireAuth, (req, res) => {
    req.session = null;
    res.redirect('/login?logout=1');
  });

  // ------------------------------------------------------------------
  // Tableau de bord
  // ------------------------------------------------------------------

  app.get(
    '/',
    requireAuth,
    asyncHandler(async (req, res) => {
      const configData = await store.load();
      let currentServerSettings = null;
      try {
        currentServerSettings = await serverStore.load();
      } catch (err) {
        console.warn('[dofus-poto] réglages serveur indisponibles :', err.message);
      }
      res.render('dashboard', {
        title: 'Tableau de bord',
        page: 'dashboard',
        stats: domain.stats(configData),
        topMaps: domain.topMaps(configData),
        recentBots: configData.bots.slice(0, 6),
        serverSettings: currentServerSettings,
      });
    }),
  );

  // ------------------------------------------------------------------
  // Bots
  // ------------------------------------------------------------------

  app.get(
    '/bots',
    requireAuth,
    asyncHandler(async (req, res) => {
      const configData = await store.load();
      const q = String(req.query.q ?? '').trim();
      const needle = q.toLowerCase();
      const bots = configData.bots.filter((bot) => {
        if (!needle) return true;
        const haystack = [
          bot.name,
          bot.mapId,
          bot.traveler ? 'voyageur' : 'statique',
          bot.teleportBack ? 'convoi astrub' : '',
          ...(Array.isArray(bot.route) ? bot.route : []),
          domain.breedLabel(bot.breed),
        ]
          .join(' ')
          .toLowerCase();
        return haystack.includes(needle);
      });
      res.render('bots/index', {
        title: 'Bots',
        page: 'bots',
        bots,
        totalBots: configData.bots.length,
        q,
        stats: domain.stats(configData),
      });
    }),
  );

  app.get('/bots/new', requireAuth, (req, res) => {
    res.render('bots/form', {
      title: 'Nouveau bot',
      page: 'bots',
      form: domain.emptyBotForm(),
      originalName: '',
      isNew: true,
      error: null,
    });
  });

  app.get(
    '/bots/:name/edit',
    requireAuth,
    asyncHandler(async (req, res) => {
      const name = req.params.name;
      const configData = await store.load();
      const index = domain.findBotIndex(configData, name);
      if (index === -1) {
        setFlash(req, 'danger', `Bot introuvable : ${name}`);
        return res.redirect('/bots');
      }
      res.render('bots/form', {
        title: `Modifier ${name}`,
        page: 'bots',
        form: domain.botFormFromBot(configData.bots[index]),
        originalName: name,
        isNew: false,
        error: null,
      });
    }),
  );

  app.post(
    '/bots',
    requireAuth,
    asyncHandler(async (req, res) => {
      const originalName = String(req.body.originalName ?? '').trim();
      const configData = await store.load();
      try {
        const result = domain.saveBot(configData, req.body, originalName);
        await store.save(configData);
        await notifyGameSafe(
          req,
          result.isNew
            ? `Bot « ${result.name} » ajouté par un administrateur.`
            : `Bot « ${result.name} » mis à jour par un administrateur.`,
          false,
        );
        setFlash(
          req,
          'success',
          result.isNew ? `Bot « ${result.name} » ajouté.` : `Bot « ${result.name} » mis à jour.`,
        );
        setFlash(req, 'info', 'Le serveur de jeu applique les changements automatiquement.');
        return res.redirect('/bots');
      } catch (err) {
        if (err instanceof domain.ValidationError) {
          return res.status(422).render('bots/form', {
            title: originalName ? `Modifier ${originalName}` : 'Nouveau bot',
            page: 'bots',
            form: domain.botFormFromBody(req.body),
            originalName,
            isNew: !originalName,
            error: err.message,
          });
        }
        throw err;
      }
    }),
  );

  app.post(
    '/bots/:name/toggle',
    requireAuth,
    asyncHandler(async (req, res) => {
      const configData = await store.load();
      try {
        const result = domain.toggleBot(configData, req.params.name);
        await store.save(configData);
        await notifyGameSafe(
          req,
          `Bot « ${result.name} » ${result.enabled ? 'activé' : 'désactivé'} par un administrateur.`,
          false,
        );
        setFlash(
          req,
          'success',
          `Bot « ${result.name} » ${result.enabled ? 'activé' : 'désactivé'}.`,
        );
      } catch (err) {
        if (err instanceof domain.ValidationError) setFlash(req, 'danger', err.message);
        else throw err;
      }
      res.redirect(safeLocalPath(req.body.returnTo, '/bots'));
    }),
  );

  app.post(
    '/bots/:name/delete',
    requireAuth,
    asyncHandler(async (req, res) => {
      const configData = await store.load();
      try {
        const result = domain.deleteBot(configData, req.params.name);
        await store.save(configData);
        await notifyGameSafe(req, `Bot « ${result.name} » supprimé par un administrateur.`, false);
        let message = `Bot « ${result.name} » supprimé.`;
        if (result.removedConversations > 0) {
          message += ` ${result.removedConversations} conversation(s) vide(s) supprimée(s).`;
        }
        setFlash(req, 'success', message);
      } catch (err) {
        if (err instanceof domain.ValidationError) setFlash(req, 'danger', err.message);
        else throw err;
      }
      res.redirect('/bots');
    }),
  );

  // ------------------------------------------------------------------
  // Conversations
  // ------------------------------------------------------------------

  app.get(
    '/conversations',
    requireAuth,
    asyncHandler(async (req, res) => {
      const configData = await store.load();
      res.render('conversations/index', {
        title: 'Conversations',
        page: 'conversations',
        local: configData.conversations,
        incarnam: configData.incarnamConversations,
      });
    }),
  );

  app.get('/conversations/new', requireAuth, (req, res) => {
    const kind = domain.normalizeKind(req.query.kind);
    res.render('conversations/form', {
      title: kind === 'incarnam' ? 'Nouvelle conversation Incarnam' : 'Nouvelle conversation locale',
      page: 'conversations',
      form: domain.emptyConversationForm(kind),
      isNew: true,
      error: null,
    });
  });

  app.get(
    '/conversations/:kind/:index/edit',
    requireAuth,
    asyncHandler(async (req, res) => {
      const kind = domain.normalizeKind(req.params.kind);
      const index = Number.parseInt(req.params.index, 10);
      const configData = await store.load();
      const list = configData[domain.kindKey(kind)];
      if (!Number.isInteger(index) || index < 0 || index >= list.length) {
        setFlash(req, 'danger', 'Conversation introuvable.');
        return res.redirect('/conversations');
      }
      res.render('conversations/form', {
        title: `Modifier ${list[index].id || `#${index}`}`,
        page: 'conversations',
        form: domain.conversationFormFromConv(list[index], kind, index),
        isNew: false,
        error: null,
      });
    }),
  );

  app.post(
    '/conversations',
    requireAuth,
    asyncHandler(async (req, res) => {
      const configData = await store.load();
      try {
        const result = domain.saveConversation(configData, req.body);
        await store.save(configData);
        await notifyGameSafe(req, 'Conversations mises à jour par un administrateur.', false);
        setFlash(
          req,
          'success',
          result.index === Number.parseInt(req.body.index, 10) && Number.parseInt(req.body.index, 10) >= 0
            ? `Conversation « ${result.id} » mise à jour.`
            : `Conversation « ${result.id} » ajoutée.`,
        );
        return res.redirect('/conversations');
      } catch (err) {
        if (err instanceof domain.ValidationError) {
          return res.status(422).render('conversations/form', {
            title: domain.normalizeKind(req.body.kind) === 'incarnam'
              ? 'Conversation Incarnam'
              : 'Conversation locale',
            page: 'conversations',
            form: domain.conversationFormFromBody(req.body),
            isNew: domain.toInt(req.body.index, -1) < 0,
            error: err.message,
          });
        }
        throw err;
      }
    }),
  );

  app.post(
    '/conversations/:kind/:index/toggle',
    requireAuth,
    asyncHandler(async (req, res) => {
      const configData = await store.load();
      try {
        const result = domain.toggleConversation(configData, req.params.kind, req.params.index);
        await store.save(configData);
        await notifyGameSafe(req, 'Conversations mises à jour par un administrateur.', false);
        setFlash(
          req,
          'success',
          `Conversation « ${result.id} » ${result.enabled ? 'activée' : 'désactivée'}.`,
        );
      } catch (err) {
        if (err instanceof domain.ValidationError) setFlash(req, 'danger', err.message);
        else throw err;
      }
      res.redirect('/conversations');
    }),
  );

  app.post(
    '/conversations/:kind/:index/delete',
    requireAuth,
    asyncHandler(async (req, res) => {
      const configData = await store.load();
      try {
        const result = domain.deleteConversation(configData, req.params.kind, req.params.index);
        await store.save(configData);
        await notifyGameSafe(req, 'Conversations mises à jour par un administrateur.', false);
        setFlash(req, 'success', `Conversation « ${result.id} » supprimée.`);
      } catch (err) {
        if (err instanceof domain.ValidationError) setFlash(req, 'danger', err.message);
        else throw err;
      }
      res.redirect('/conversations');
    }),
  );

  // ------------------------------------------------------------------
  // Réglages serveur (rates, gameplay, modes)
  // ------------------------------------------------------------------

  app.get(
    '/server',
    requireAuth,
    asyncHandler(async (req, res) => {
      const settings = await serverStore.load();
      res.render('server', {
        title: 'Serveur',
        page: 'server',
        sections: serverSettings.SERVER_SECTIONS,
        form: serverSettings.formFromSettings(settings),
        error: null,
      });
    }),
  );

  app.post(
    '/server',
    requireAuth,
    asyncHandler(async (req, res) => {
      try {
        let previous = null;
        try {
          previous = await serverStore.load();
        } catch (err) {
          previous = null;
        }
        const parsed = serverSettings.settingsFromBody(req.body);
        await serverStore.save(parsed);
        const changedSections = serverSettings.SERVER_SECTIONS
          .filter((section) =>
            section.fields.some(
              (field) => String(previous?.[section.key]?.[field.key]) !== String(parsed[section.key]?.[field.key]),
            ),
          )
          .map((section) => section.title);
        const message = changedSections.length
          ? `Réglages serveur modifiés (${changedSections.join(', ')}) par un administrateur.`
          : 'Réglages serveur enregistrés par un administrateur.';
        await notifyGameSafe(req, message, false);
        setFlash(req, 'success', 'Réglages serveur enregistrés : le serveur de jeu les applique à chaud.');
        return res.redirect('/server');
      } catch (err) {
        if (err instanceof domain.ValidationError) {
          return res.status(422).render('server', {
            title: 'Serveur',
            page: 'server',
            sections: serverSettings.SERVER_SECTIONS,
            form: serverSettings.formFromBody(req.body),
            error: err.message,
          });
        }
        throw err;
      }
    }),
  );

  // ------------------------------------------------------------------
  // Test de connexion à l'agent conversationnel (Ollama)
  // ------------------------------------------------------------------

  app.post(
    '/server/botchat/test',
    requireAuth,
    asyncHandler(async (req, res) => {
      let settings;
      try {
        settings = await serverStore.load();
      } catch (err) {
        setFlash(req, 'danger', `Réglages serveur illisibles : ${err.message}`);
        return res.redirect('/server');
      }
      const botChat = settings.botChat || {};
      const base = String(botChat.url || '').replace(/\/+$/, '');
      const wanted = String(botChat.model || '').trim();
      if (!base) {
        setFlash(req, 'danger', "URL Ollama vide dans les réglages.");
        return res.redirect('/server');
      }
      try {
        const response = await fetchImpl(`${base}/api/tags`, { signal: AbortSignal.timeout(4000) });
        if (!response.ok) throw new Error(`HTTP ${response.status}`);
        const data = await response.json();
        const models = Array.isArray(data.models)
          ? data.models.map((m) => String((m && (m.name || m.model)) || '')).filter(Boolean)
          : [];
        const installed = models.some((name) => name === wanted || name === `${wanted}:latest`);
        if (installed) {
          setFlash(req, 'success', `Ollama répond sur ${base} : le modèle « ${wanted} » est installé (${models.length} modèle${models.length > 1 ? 's' : ''} disponible${models.length > 1 ? 's' : ''}).`);
        } else {
          const list = models.length ? models.join(', ') : 'aucun';
          setFlash(req, 'danger', `Ollama répond sur ${base} mais le modèle « ${wanted} » n'est pas installé. Modèles disponibles : ${list}.`);
        }
      } catch (err) {
        setFlash(req, 'danger', `Ollama injoignable sur ${base} : ${err.message}`);
      }
      return res.redirect('/server');
    }),
  );

  // ------------------------------------------------------------------
  // Agent conversationnel : état, mémoire, test du modèle
  // ------------------------------------------------------------------

  async function renderBotChatPage(req, res, { testResult = null, status = 200 } = {}) {
    let settings = null;
    let settingsError = null;
    try {
      settings = (await serverStore.load()).botChat;
    } catch (err) {
      settingsError = err.message;
    }
    const state = await botChat.readState(config.botChatDir);
    return res.status(status).render('botchat/index', {
      title: 'Agent IA',
      page: 'botchat',
      settings,
      settingsError,
      state,
      testResult,
    });
  }

  app.get(
    '/botchat',
    requireAuth,
    asyncHandler(async (req, res) => {
      await renderBotChatPage(req, res);
    }),
  );

  app.post(
    '/botchat/test',
    requireAuth,
    asyncHandler(async (req, res) => {
      const prompt = String(req.body.prompt || '').trim();
      let testResult;
      try {
        const settings = (await serverStore.load()).botChat;
        const reply = await botChat.testModel(fetchImpl, settings, prompt);
        testResult = { ok: true, prompt, reply };
      } catch (err) {
        testResult = { ok: false, prompt, error: err.message };
      }
      await renderBotChatPage(req, res, { testResult });
    }),
  );

  app.post(
    '/botchat/forget',
    requireAuth,
    asyncHandler(async (req, res) => {
      try {
        await botChat.forgetConversation(config.botChatDir, req.body.conversationKey);
        setFlash(req, 'success', 'Demande d\'oubli envoyée au serveur de jeu.');
      } catch (err) {
        setFlash(req, 'danger', `Impossible d'oublier cette conversation : ${err.message}`);
      }
      res.redirect('/botchat');
    }),
  );

  app.post(
    '/botchat/forget-all',
    requireAuth,
    asyncHandler(async (req, res) => {
      try {
        await botChat.forgetAll(config.botChatDir);
        setFlash(req, 'success', 'Demande d\'oubli de toutes les conversations envoyée au serveur de jeu.');
      } catch (err) {
        setFlash(req, 'danger', `Impossible d'oublier les conversations : ${err.message}`);
      }
      res.redirect('/botchat');
    }),
  );

  // ------------------------------------------------------------------
  // Sorts (table `sorts` de la base de jeu)
  // ------------------------------------------------------------------

  function renderSpellForm(res, { status = 200, spell, form, levels, error }) {
    const spellClass = spells.classInfoForId(spell.id);
    res.status(status).render('spells/form', {
      title: `Modifier ${spell.nom}`,
      page: 'spells',
      spell,
      spellClass,
      form,
      levels: levels || spells.levelsFromSpell(spell),
      effectOptions: spells.effectOptions(),
      iconUrl: spells.spellIconUrl(spell.id),
      error: error || null,
    });
  }

  function parseSpellId(value) {
    const raw = String(value ?? '');
    if (!/^\d+$/.test(raw)) return null;
    const id = Number.parseInt(raw, 10);
    return Number.isSafeInteger(id) ? id : null;
  }

  app.get(
    '/spells',
    requireAuth,
    asyncHandler(async (req, res) => {
      const allSpells = await spellStore.loadAll();
      const counts = spells.buildTabCounts(allSpells);
      const allowedClasses = new Set(['all', 'common', 'autres', ...spells.CLASSES.map((cls) => cls.key)]);
      const rawClass = typeof req.query.class === 'string' ? req.query.class : 'all';
      const selectedClass = allowedClasses.has(rawClass) ? rawClass : 'all';
      const q = String(req.query.q ?? '').trim();

      const filtered = spells.filterSpells(allSpells, { q, classKey: selectedClass });
      const groups = spells.groupSpells(filtered, {
        openOthers: selectedClass === 'autres' || Boolean(q),
      });

      const tabs = [
        { key: 'all', name: 'Tous les sorts', count: counts.all },
        ...spells.CLASSES.map((cls) => ({ key: cls.key, name: cls.name, color: cls.color, count: counts[cls.key] })),
        { key: 'common', name: spells.COMMON_GROUP.name, color: spells.COMMON_GROUP.color, count: counts.common },
        { key: 'autres', name: spells.OTHER_GROUP.name, color: spells.OTHER_GROUP.color, count: counts.autres },
      ];

      res.render('spells/index', {
        title: 'Sorts',
        page: 'spells',
        groups,
        tabs,
        totalSpells: allSpells.length,
        filteredCount: filtered.length,
        selectedClass,
        q,
      });
    }),
  );

  app.get(
    '/spells/:id/edit',
    requireAuth,
    asyncHandler(async (req, res) => {
      const id = parseSpellId(req.params.id);
      if (id === null) {
        return res.status(404).render('error', {
          title: 'Sort introuvable',
          page: 'spells',
          code: 404,
          message: "Ce sort n'existe pas.",
        });
      }
      const spell = await spellStore.get(id);
      if (!spell) {
        setFlash(req, 'danger', `Sort introuvable : #${id}`);
        return res.redirect('/spells');
      }
      renderSpellForm(res, {
        spell,
        form: spells.formFromSpell(spell),
        levels: spells.levelsFromSpell(spell),
      });
    }),
  );

  app.post(
    '/spells/:id',
    requireAuth,
    asyncHandler(async (req, res) => {
      const id = parseSpellId(req.params.id);
      if (id === null) {
        return res.status(404).render('error', {
          title: 'Sort introuvable',
          page: 'spells',
          code: 404,
          message: "Ce sort n'existe pas.",
        });
      }
      const existing = await spellStore.get(id);
      if (!existing) {
        setFlash(req, 'danger', `Sort introuvable : #${id}`);
        return res.redirect('/spells');
      }
      try {
        const updated = spells.spellFromBody(req.body, existing);
        await spellStore.update(updated);
        await bumpSpellLangVersion();
        await notifyGameSafe(
          req,
          `Sort « ${updated.nom} » mis à jour par un administrateur.`,
          true,
        );
        const info = spells.classInfoForId(id);
        setFlash(req, 'success', `Sort « ${updated.nom} » enregistré.`);
        setFlash(
          req,
          'info',
          'Le serveur de jeu recharge les sorts automatiquement ; l’affichage dans le client Dofus sera mis à jour au prochain lancement du client.',
        );
        return res.redirect(`/spells?class=${info.key}#spell-${id}`);
      } catch (err) {
        if (err instanceof domain.ValidationError) {
          return renderSpellForm(res, {
            status: 422,
            spell: existing,
            form: spells.formFromBody(req.body),
            levels: spells.levelsFromBody(req.body),
            error: err.message,
          });
        }
        throw err;
      }
    }),
  );

  // ------------------------------------------------------------------
  // Phrases & réglages
  // ------------------------------------------------------------------

  const settingsForm = (data) => ({
    greetingCooldownMinutes: domain.toInt(data.greetingCooldownMinutes, 10),
    phrases: Array.isArray(data.phrases) ? data.phrases.join('\n') : '',
    incarnamMessages: Array.isArray(data.incarnamMessages) ? data.incarnamMessages.join('\n') : '',
    greetings: Array.isArray(data.greetings) ? data.greetings.join('\n') : '',
  });

  app.get(
    '/settings',
    requireAuth,
    asyncHandler(async (req, res) => {
      const configData = await store.load();
      res.render('settings', {
        title: 'Phrases & réglages',
        page: 'settings',
        form: settingsForm(configData),
        error: null,
      });
    }),
  );

  app.post(
    '/settings',
    requireAuth,
    asyncHandler(async (req, res) => {
      const configData = await store.load();
      try {
        domain.saveSettings(configData, req.body);
        await store.save(configData);
        await notifyGameSafe(req, 'Phrases et réglages mis à jour par un administrateur.', false);
        setFlash(req, 'success', 'Phrases et réglages globaux enregistrés.');
        return res.redirect('/settings');
      } catch (err) {
        if (err instanceof domain.ValidationError) {
          return res.status(422).render('settings', {
            title: 'Phrases & réglages',
            page: 'settings',
            form: {
              greetingCooldownMinutes: req.body.greetingCooldownMinutes ?? '',
              phrases: String(req.body.phrases ?? ''),
              incarnamMessages: String(req.body.incarnamMessages ?? ''),
              greetings: String(req.body.greetings ?? ''),
            },
            error: err.message,
          });
        }
        throw err;
      }
    }),
  );

  // ------------------------------------------------------------------
  // JSON brut & rechargement
  // ------------------------------------------------------------------

  app.get(
    '/raw',
    requireAuth,
    asyncHandler(async (req, res) => {
      const configData = await store.load();
      res.render('raw', {
        title: 'JSON brut',
        page: 'raw',
        rawText: `${JSON.stringify(configData, null, 2)}\n`,
        error: null,
      });
    }),
  );

  app.post(
    '/raw',
    requireAuth,
    asyncHandler(async (req, res) => {
      const rawText = String(req.body.raw_json ?? '');
      try {
        const parsed = domain.applyRawJson(rawText);
        await store.save(parsed);
        await notifyGameSafe(req, 'Configuration des bots mise à jour par un administrateur.', false);
        setFlash(req, 'success', 'JSON brut enregistré.');
        return res.redirect('/raw');
      } catch (err) {
        if (err instanceof domain.ValidationError) {
          return res.status(422).render('raw', {
            title: 'JSON brut',
            page: 'raw',
            rawText,
            error: err.message,
          });
        }
        throw err;
      }
    }),
  );

  app.post(
    '/reload',
    requireAuth,
    asyncHandler(async (req, res) => {
      const configData = await store.load();
      await store.save(configData);
      await bumpSpellLangVersion();
      await notifyGameSafe(req, 'Le serveur a été rechargé par un administrateur.', true);
      setFlash(
        req,
        'success',
        'Rechargement demandé : le serveur de jeu va relire les bots et les sorts sous quelques secondes.',
      );
      res.redirect(safeLocalPath(req.body.returnTo, '/'));
    }),
  );

  // ------------------------------------------------------------------
  // Cartes du jeu (sélecteur visuel)
  // ------------------------------------------------------------------

  app.post(
    '/hdv/reseed',
    requireAuth,
    asyncHandler(async (req, res) => {
      try {
        await notifyHdvReseed();
        setFlash(req, 'success', 'Réapprovisionnement des HDV demandé : le serveur de jeu va recréer tout le stock sous quelques secondes.');
      } catch (err) {
        console.warn('[dofus-poto] impossible de demander le réapprovisionnement des HDV :', err.message);
        setFlash(req, 'warn', 'Impossible de demander le réapprovisionnement des HDV.');
      }
      res.redirect(safeLocalPath(req.body.returnTo, '/'));
    }),
  );

  app.get(
    '/api/maps/subareas',
    requireAuth,
    asyncHandler(async (req, res) => {
      const subareas = await mapService.getSubareas();
      res.json({
        subareas: subareas.map((s) => ({
          id: s.id,
          name: s.name,
          count: s.count,
          minX: s.minX,
          maxX: s.maxX,
          minY: s.minY,
          maxY: s.maxY,
        })),
      });
    }),
  );

  app.get(
    '/api/maps',
    requireAuth,
    asyncHandler(async (req, res) => {
      const q = String(req.query.q ?? '').trim();
      if (q) {
        return res.json({ mode: 'search', maps: await mapService.searchMaps(q) });
      }
      const subarea = Number.parseInt(req.query.subarea, 10);
      if (Number.isInteger(subarea)) {
        const group = await mapService.getSubareaMaps(subarea);
        if (!group) return res.status(404).json({ error: 'Zone introuvable' });
        return res.json({ mode: 'subarea', ...group });
      }
      const group = await mapService.getSubareaMaps(445);
      if (!group) return res.status(404).json({ error: 'Zone introuvable' });
      res.json({ mode: 'subarea', ...group });
    }),
  );

  app.get(
    '/api/maps/:id',
    requireAuth,
    asyncHandler(async (req, res) => {
      const id = Number.parseInt(req.params.id, 10);
      if (!Number.isInteger(id) || id <= 0) return res.status(400).json({ error: 'Identifiant invalide' });
      try {
        const data = await mapService.getMapPreview(id);
        if (!data) return res.status(404).json({ error: 'Carte introuvable' });
        res.json(data);
      } catch (err) {
        console.error('[dofus-poto] carte indisponible :', err.message);
        res.status(503).json({ error: 'Cartes indisponibles : ' + err.message });
      }
    }),
  );

  // ------------------------------------------------------------------
  // 404 / erreurs
  // ------------------------------------------------------------------

  app.use((req, res) => {
    res.status(404).render('error', {
      title: 'Page introuvable',
      page: '',
      code: 404,
      message: "La page demandée n'existe pas.",
    });
  });

  app.use((err, req, res, next) => {
    console.error('[dofus-poto]', err);
    if (res.headersSent) return next(err);
    res.status(500).render('error', {
      title: 'Erreur',
      page: '',
      code: 500,
      message: err.message || 'Une erreur interne est survenue.',
    });
  });

  return app;
}

module.exports = { createApp, safeEqual, safeLocalPath };
