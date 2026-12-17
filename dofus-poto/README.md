# Dofus-poto

Nouveau site sur mesure (Node.js + Express + EJS) pour administrer le serveur de jeu et les bots d'Incarnam.

## Fonctionnalités

- **Tableau de bord** : statistiques des bots/conversations, rates actuels du serveur, cartes les plus peuplées.
- **Bots** : création, modification, suppression, activation/désactivation, recherche. Gestion des bots statiques, voyageurs et convois Astrub.
- **Serveur** : rates XP / drop / kamas / métiers / forgemagie / honneur, seuil de prospection, réglages des nouveaux personnages, limites, modes saisonniers et événements. Les changements sont appliqués à chaud par le serveur de jeu.
- **Conversations** : gestion des conversations locales (chat de carte) et Incarnam (canal `^`).
- **Phrases & réglages** : phrases globales, messages Incarnam, salutations et cooldown.
- **JSON brut** : édition avancée de `bots.json` avec validation.
- Authentification par session + protection CSRF, sauvegardes automatiques `.bak`, écriture atomique des fichiers.

## Accès

- URL par défaut : `http://localhost/` (port `WEB_PORT`, 80 par défaut)
- Ancien portail StarLoco conservé sur `http://localhost:8081/` (`LEGACY_WEB_PORT`)
- Identifiants par défaut : `admin` / `admin` (`DOFUS_POTO_USER` / `DOFUS_POTO_PASSWORD` à définir dans `starloco-docker/.env`)

## Variables d'environnement

| Variable | Défaut | Description |
|----------|--------|-------------|
| `PORT` | `3000` | Port interne du serveur Node |
| `BOTS_CONFIG_PATH` | `/data/bot/bots.json` (Docker) | Fichier de configuration des bots |
| `SERVER_CONFIG_PATH` | `/data/server/server.json` (Docker) | Fichier des réglages serveur |
| `ADMIN_USER` | `admin` | Nom d'utilisateur admin |
| `ADMIN_PASSWORD` | `admin` | Mot de passe admin |
| `SESSION_SECRET` | aléatoire au démarrage | Clé de signature des cookies de session |

## Fichiers partagés avec le serveur de jeu

- `starloco-docker/bot/bots.json` : configuration des bots, surveillée par `BotManager` (rechargement à chaud).
- `starloco-docker/server-settings/server.json` : surcharges serveur (rates, démarrage, gameplay, modes), surveillées par `ServerSettings` et appliquées à chaud aux champs de `Config`.

## Développement local

```bash
cd dofus-poto
npm install
npm test
BOTS_CONFIG_PATH=../starloco-docker/bot/bots.json \
SERVER_CONFIG_PATH=../starloco-docker/server-settings/server.json \
npm start
```

## Docker

Le service `dofus-poto` est déclaré dans `starloco-docker/docker-compose.yml` :

```bash
cd starloco-docker
docker compose up -d --build dofus-poto game
```
