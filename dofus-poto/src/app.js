'use strict';

const path = require('path');
const crypto = require('crypto');
const express = require('express');
const helmet = require('helmet');
const cookieSession = require('cookie-session');
const { BotStore } = require('./bot-store');
const serverSettings = require('./server-settings');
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
  const app = express();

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
        const parsed = serverSettings.settingsFromBody(req.body);
        await serverStore.save(parsed);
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
      setFlash(req, 'success', 'Rechargement demandé : le serveur de jeu appliquera la configuration sous quelques secondes.');
      res.redirect(safeLocalPath(req.body.returnTo, '/'));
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
