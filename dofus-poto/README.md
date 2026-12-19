# Dofus-poto

Nouveau site sur mesure (Node.js + Express + EJS) pour administrer le serveur de jeu et les bots d'Incarnam.

## Fonctionnalités

- **Tableau de bord** : statistiques des bots/conversations, rates actuels du serveur, cartes les plus peuplées.
- **Bots** : création, modification, suppression, activation/désactivation, recherche. Gestion des bots statiques, voyageurs et convois Astrub.
- **Sélecteur de carte visuel** : dans le formulaire de bot, cliquez sur « Choisir sur la carte » pour parcourir les vraies cartes du jeu (rendues depuis les données et textures du client Dofus Retro) et remplir automatiquement le `mapId` — également utilisable pour ajouter des cartes à une route de voyageur.
- **Serveur** : rates XP / drop / kamas / métiers / forgemagie / honneur, seuil de prospection, réglages des nouveaux personnages, limites, modes saisonniers et événements, ainsi que l'agent conversationnel des bots (`botChat` : Ollama local, modèle, cooldown, délai humain, mémoire par joueur/bot, relation, relances). Les changements sont appliqués à chaud par le serveur de jeu.
- **Agent IA** : statistiques et dernières réponses générées, conversations en mémoire avec relation/affinité par joueur, relances programmées, test direct du modèle et oubli d'une conversation ou de toute la mémoire.
- **Sorts** : liste de tous les sorts du jeu rangés par classe avec leurs icônes (extraites du client dans `public/img/spells/`), recherche par nom ou ID, filtre par classe et édition complète des colonnes de la table `sorts` (base `starloco_game`). Le formulaire d’édition découpe chaque niveau en champs lisibles (coût en PA, portée, taux de CC/EC, niveau requis, options, effets nommés avec valeur, durée, chance et jet) et conserve automatiquement les champs techniques. Les modifications sont appliquées à chaud par le serveur de jeu (fichier sentinelle `spells-reload.json` surveillé par `SpellReloader`) et un message rouge est diffusé aux joueurs connectés ; le bouton « Recharger le jeu » force également la relecture des sorts et des bots. Le SWF de langue des sorts (`spells_fr_<version>.swf`) est généré dynamiquement depuis la base et servi via le proxy nginx du service `web`, avec un numéro de version incrémenté à chaque modification pour que le client Dofus le recharge au prochain lancement.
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
| `SPELLS_RELOAD_PATH` | `spells-reload.json` à côté de `SERVER_CONFIG_PATH` | Fichier sentinelle écrit par dofus-poto et surveillé par `SpellReloader` pour recharger les sorts à chaud et diffuser les messages d'administration |
| `LANG_DIR` | `/data/lang` (Docker), `starloco-docker/web/public/lang` (local) | Fichiers de langue du client Dofus (lecture du SWF de base et de `versions_fr.txt`) |
| `MARIADB_HOST` | `127.0.0.1` (`mariadb` dans Docker) | Hôte MariaDB pour la table `sorts` |
| `MARIADB_PORT` | `3306` | Port MariaDB |
| `MARIADB_DATABASE` | `starloco_game` | Base contenant la table `sorts` |
| `STARLOCO_DB_USER` | `starloco` | Utilisateur MariaDB |
| `STARLOCO_DB_PASSWORD_FILE` | `/run/secrets/starloco_db_password_secret` (Docker) | Fichier contenant le mot de passe MariaDB |
| `STARLOCO_DB_PASSWORD` | vide (ou secret local en développement) | Mot de passe MariaDB si aucun fichier n'est fourni |

## Fichiers partagés avec le serveur de jeu

- `starloco-docker/bot/bots.json` : configuration des bots, surveillée par `BotManager` (rechargement à chaud).
- `starloco-docker/server-settings/server.json` : surcharges serveur (rates, démarrage, gameplay, modes, section `botChat` pour l'agent conversationnel Ollama des bots), surveillées par `ServerSettings` et appliquées à chaud aux champs de `Config` et à `BotChatAgent`.
- Base MariaDB `starloco_game`, table `sorts` : sorts du jeu lus par `SpellData` et rechargés à chaud par `SpellReloader` quand `server-settings/spells-reload.json` change ; modifiables depuis la page **Sorts** de dofus-poto (le service `dofus-poto` utilise le secret `starloco_db_password_secret`).
- `starloco-docker/web/public/lang/` : miroir en lecture seule des fichiers de langue du client. Les routes `/lang/versions_fr.txt` et `/lang/swf/spells_fr_<version>.swf` sont servies par dofus-poto via le proxy nginx du service `web` ; le SWF des sorts est reconstruit depuis la base (métadonnées de base dans `src/spell-baseline.json.gz`).

## Cartes du jeu

- Les textures de sol sont extraites du client (`clips/gfx/g1.swf` et `g2.swf`) vers `public/map-assets/` par :
  `python scripts/extract-map-assets.py`
- Les données de cartes (`mapData`, coordonnées, sous-zones) viennent de la base `starloco_game.maps`.
- Les métadonnées (`backgroundNum`, etc.) sont lues dans `client-dofus-retro-1.39.8/resources/app/retroclient/data/maps` monté dans `/data/map-swfs` (`MAP_SWF_DIR`).
- API : `GET /api/maps/subareas`, `GET /api/maps?subarea=445`, `GET /api/maps/:id`.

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
