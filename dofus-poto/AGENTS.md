# AGENTS.md — Dofus-poto (site de gestion du serveur de jeu)

Guide destiné aux agents qui modifient le panneau d'administration `dofus-poto/`.
Lire aussi `../AGENTS.md` (règles du dépôt, stack Docker, serveur de jeu).

## Rôle du site

Panneau d'administration web sur mesure (indépendant de l'ancien portail `starloco-docker/web`) :

- gestion des bots d'Incarnam / Astrub (`bots.json`) ;
- gestion des conversations, phrases et salutations ;
- sélecteur visuel des vraies cartes du jeu (remplit `mapId` et routes) ;
- réglages serveur appliqués à chaud (`server.json` : rates, démarrage, gameplay, modes) ;
- édition des sorts (`table sorts` dans MariaDB) ;
- éditeur JSON brut, sauvegardes `.bak`, écriture atomique ;
- authentification admin par session + CSRF.

Accès : `http://localhost/` (port `WEB_PORT`, 80 par défaut). Ancien portail sur `http://localhost:8081/`.

## Stack et arborescence

- **Node.js 22 + Express 4 + EJS**, JS vanilla, CSS maison. Pas de build front.
- Dépendances : `express`, `ejs`, `cookie-session`, `helmet`, `mysql2`.
- Image Docker : `Dockerfile` (node:22-alpine, utilisateur `node`, healthcheck `/health`).

```text
dofus-poto/
├── AGENTS.md                  # ce guide
├── README.md                  # documentation utilisateur
├── Dockerfile / package.json
├── src/
│   ├── server.js              # démarrage HTTP (PORT)
│   ├── config.js              # env + lecture secret DB
│   ├── app.js                 # création Express, middlewares, toutes les routes
│   ├── domain.js              # règles métier bots/conversations + ValidationError
│   ├── bot-store.js           # lecture/écriture atomique bots.json
│   ├── server-settings.js     # schéma + validation + stockage server.json
│   ├── spell-store.js         # accès MySQL table sorts
│   ├── spells.js              # classement/validation/icônes des sorts
│   └── map-service.js         # index cartes, mapData, SWF metadata, décryptage
├── views/                     # templates EJS (partials/, bots/, conversations/, spells/, ...)
├── public/
│   ├── css/app.css
│   ├── js/app.js              # confirmations, couleurs, champs voyageur
│   ├── js/map-picker.js       # modal + rendu canvas des cartes
│   ├── img/spells/            # icônes de sorts
│   └── map-assets/            # généré : grounds*.webp + grounds.json
├── scripts/extract-map-assets.py
└── test/                      # node:test (domain, stores, routes, spells)
```

## Commandes utiles

```bash
cd dofus-poto
npm install
npm test                       # node --test test/*.test.js (doit rester vert)
npm start                      # serveur local (PORT=3000 par défaut)

# Docker (depuis starloco-docker/)
docker compose up -d --build dofus-poto
docker logs dofus-poto --tail 50
curl http://localhost/health   # {"status":"ok","bots":N}

# Régénérer les textures de cartes depuis le client Dofus Retro
cd dofus-poto
python scripts/extract-map-assets.py
```

Après toute modification de `src/`, `views/`, `public/` ou `Dockerfile` : reconstruire le conteneur `dofus-poto`
(`docker compose up -d --build dofus-poto`). Le code n'est pas monté en volume : seul `public/` n'est copié qu'au build.

## Configuration / variables d'environnement

Lues dans `src/config.js` :

| Variable | Défaut / Docker | Rôle |
|---|---|---|
| `PORT` | `3000` | port interne Express |
| `BOTS_CONFIG_PATH` | `/data/bot/bots.json` | fichier bots partagé avec `game` |
| `SERVER_CONFIG_PATH` | `/data/server/server.json` | réglages serveur partagés avec `game` |
| `BOT_CHAT_DIR` | `/data/bot-chat` (Docker) | dossier partagé avec `game` : état/mémoire de l'agent IA et commandes d'oubli |
| `MAP_SWF_DIR` | `/data/map-swfs` (Docker) | SWF de cartes du client (lecture seule) |
| `ADMIN_USER` / `ADMIN_PASSWORD` | `admin` / `admin` (`DOFUS_POTO_USER/PASSWORD`) | compte admin |
| `SESSION_SECRET` | aléatoire (`DOFUS_POTO_SESSION_SECRET`) | signature cookie de session |
| `MARIADB_HOST` / `MARIADB_PORT` / `MARIADB_DATABASE` | `mariadb` / `3306` / `starloco_game` | base de jeu |
| `STARLOCO_DB_USER` | `starloco` | utilisateur MariaDB |
| `STARLOCO_DB_PASSWORD_FILE` | `/run/secrets/starloco_db_password_secret` | mot de passe DB (sinon `STARLOCO_DB_PASSWORD`, sinon secret local en dev) |

Le service `dofus-poto` (dans `starloco-docker/docker-compose.yml`) monte :

- `./bot:/data/bot` (lecture/écriture `bots.json`)
- `./server-settings:/data/server` (lecture/écriture `server.json`)
- `../client-dofus-retro-1.39.8/resources/app/retroclient/data/maps:/data/map-swfs:ro`

et reçoit le secret `starloco_db_password_secret`.

## Données et effets côté serveur de jeu

| Ressource | Accès site | Appliqué par `game` |
|---|---|---|
| `starloco-docker/bot/bots.json` | `BotStore` (écriture atomique, `.bak`, `updatedAt`) | rechargé à chaud par `BotManager` (surveille mtime/longueur) |
| `starloco-docker/server-settings/server.json` | `ServerSettingsStore` (validation par sections) | rechargé à chaud par `ServerSettings` → champs `Config` |
| table `sorts` (`starloco_game`) | `SpellStore` (UPDATE) | lu au démarrage de `game` uniquement → redémarrer `game` après édition |
| table `maps` + SWF cartes | lecture seule (`MapService`) | aucun impact |

**Ne pas casser les schémas attendus par le serveur de jeu** :
- `bots.json` : noms de champs (`name`, `enabled`, `breed`, `sex`, `level`, `colors`, `mapId`, `cell`, `traveler`, `route`, `teleportBack`, `returnCell`, `dwellMinMs`, `dwellMaxMs`, `startIndex`, `phrases`, `greetings`, `lumberjack`, `farmer`, `aiEnabled`, `aiPrompt`…), listes `conversations` / `incarnamConversations`, `travelEdges`, `phrases`, `incarnamMessages`, `greetings`, `greetingCooldownMinutes`.
- `server.json` : sections `rates`, `character`, `gameplay`, `modes`, `botChat`, `companion` avec les clés de `SERVER_SECTIONS` dans `src/server-settings.js`. La section `botChat` (agent conversationnel Ollama des bots) est lue à chaud par `ServerSettings` côté Java ; la section `companion` (compagnon `/compagnon`) expose `companionEnabled`, `companionMaxActive`, `companionLevelOffset`, `companionAllowedClasses` (noms de champs uniques car le formulaire poste à plat).
- Page **Agent IA** (`views/botchat/index.ejs`, `src/bot-chat.js`, routes `/botchat`, `/botchat/test`, `/botchat/forget`, `/botchat/forget-all`) : lit `bot-chat/bot-chat-state.json` partagé (`BOT_CHAT_DIR`, défaut `../starloco-docker/bot-chat`) et écrit les commandes d'oubli dans `bot-chat-command.json` (traitées par le jeu toutes les secondes). Le test de modèle appelle directement Ollama `/api/chat` avec `fetchImpl` (injectable dans les tests via `createApp({ fetchImpl })`).
- Toute sauvegarde passe par `store.save(...)` pour conserver le backup et `updatedAt`.

Bots récolteurs : le formulaire gère `lumberjack` ; les bots paysans, pêcheurs, marchands et silencieux utilisent `farmer`/`fisher`/`fishingCell`/`silent`/`merchant` (côté `game`). Si vous touchez `saveBot`/le formulaire, **préserver les drapeaux non affichés** (ne pas les perdre lors d'une édition). Chaque bot a aussi `aiEnabled` (défaut `true`) et `aiPrompt` (instructions de personnalité optionnelles pour l'agent conversationnel, 500 caractères max).

## Sécurité et conventions de code

- Toutes les pages admin et toutes les API `/api/maps*` sont protégées par `requireAuth` (session cookie `incarnam_admin`).
- **Tout POST** doit contenir `<input type="hidden" name="_csrf" value="<%= csrf %>">` : le middleware CSRF global rejette sinon en 403.
- Les formulaires suivent le pattern POST → validation → flash → redirection 302 ; en cas d'erreur de validation, re-render 422 avec le message et les valeurs saisies.
- Erreurs métier : lever `ValidationError` (de `domain.js`) ; les routes savent la convertir en message utilisateur.
- EJS : échapper toute donnée avec `<%= ... %>` (jamais `<%-` sauf `include`). Partials : `head`, `sidebar`, `topbar`, `flash`, `footer`.
- CSP Helmet : `script-src 'self'` → **pas de script inline** dans les vues ; mettre le JS dans `public/js/*.js`. Les styles inline sont autorisés (`style-src 'unsafe-inline'`).
- Les vues protégées définissent `page` (`dashboard`, `bots`, `server`, `spells`, `conversations`, `settings`, `raw`) pour l'état actif de la sidebar.
- Les stores sérialisent les écritures (file de promesses) et écrivent via fichier temporaire + `rename` (fallback écriture directe).
- `app.js` reçoit ses dépendances via `createApp({ config, store, serverStore, spellStore, mapService })` : préserver cette injection pour les tests.

## Sélecteur de carte (`map-picker.js` / `map-service.js`)

- Boutons dans `views/bots/form.ejs` : `data-map-picker="single"` cible `#mapId`, `"route"` cible `#route`.
- API : `GET /api/maps/subareas`, `GET /api/maps?subarea=...`, `GET /api/maps/:id` (JSON `{width,height,backgroundNum,cells:[g,rot,flip,level,...]}`).
- `MapService` :
  - index des cartes depuis `maps (id,width,heigth,mappos)` mis en cache mémoire ;
  - `mapData` depuis DB, déchiffré si `isMapCiphered` (clé colonne `key`, logique `CryptManager`) puis décodage base64 Dofus (alphabet `HASH`) ;
  - `backgroundNum` lu dans le SWF client `data/maps/{id}_*.swf` (tag DoAction, parseur minimal dans `map-service.js`), avec cache ;
  - cache des aperçus (max 300).
- Rendu navigateur (`public/js/map-picker.js`) : canvas `w*53 × h*27` (base), fond `backgroundNum` centré, cellules dessinées avec
  `cx=(ox+oy+1)*26.5`, `cy=(ox-oy+1)*13.5` où `orth(cell,w)` reproduit `OrthogonalProj` ; textures depuis `public/map-assets/grounds.json`.
- Les textures sont générées par `scripts/extract-map-assets.py` depuis `clips/gfx/g1.swf` et `g2.swf` (sprites/DefineShape, clips bitmap et couleurs unies, WebP). **Ne pas éditer `public/map-assets/` à la main** : relancer le script. Certaines cartes sans texture disponible retombent sur le fond (`backgroundNum`) ou un canvas vide.

## Tests

- `npm test` exécute `node --test test/*.test.js` :
  - `domain.test.js` : bots, conversations, settings, raw JSON ;
  - `stores.test.js` : `BotStore`, `ServerSettingsStore` (I/O réelles sur dossier temp) ;
  - `routes.test.js` : parcours HTTP complet (login, CSRF, pages, POST serveur/bot) avec `createApp` et fichiers temporaires ;
  - `spells.test.js` : logique de classement/validation des sorts.
- Ajouter/mettre à jour les tests pour toute nouvelle règle métier ou route. Les tests ne doivent pas dépendre de la base MariaDB ni de Docker.

## Pièges fréquents

- `npm test` doit passer avant de reconstruire l'image.
- Après modification d'un fichier de `views/` ou `public/`, rebuild obligatoire du conteneur.
- Ne pas renommer `DOFUS_POTO_*` dans `docker-compose.yml` sans mettre à jour `.env.example`/README.
- `curl http://localhost/health` vérifie le conteneur ; les pages admin redirigent vers `/login` sans session.
- Le dossier `public/map-assets/grounds/` contient ~600 WebP (~4 Mo) : le laisser hors des diffs manuelles, préférer régénérer.
- Ne jamais committer `node_modules/`, `.env`, secrets, fichiers `.bak`, logs.
