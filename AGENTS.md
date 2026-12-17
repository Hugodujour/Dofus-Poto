# AGENTS.md — Serveur privé Dofus Retro 1.39.8 (Incarnam)

Guide pour les agents qui travaillent sur ce dépôt. Lire avant toute modification.

## Vue d'ensemble

| Dossier | Rôle |
|---|---|
| `starloco-docker/` | Stack Docker (point d'entrée : `docker compose` depuis ce dossier) |
| `starloco-game-custom/` | Sources du serveur de jeu (StarLoco-Game v1.0.6 + bots Incarnam + réglages à chaud) |
| `dofus-poto/` | Panneau d'administration Node.js/Express/EJS (remplace l'ancien `bot-admin`) |
| `client-dofus-retro-1.39.8/` | Client de jeu allégé (StandAlone uniquement, non versionné) |

Services (docker compose dans `starloco-docker/`) :

| Service | Port | Notes |
|---|---|---|
| `dofus-poto` | 80 | Panneau d'admin (bots, conversations, réglages serveur). Identifiants par défaut `admin`/`admin` (`DOFUS_POTO_USER`/`DOFUS_POTO_PASSWORD` dans `.env`) |
| `web` (legacy) | 8081 (`LEGACY_WEB_PORT`) | Ancien portail StarLoco + fichiers `lang/` du client. Inscription : `http://localhost:8081/?page=register` |
| `login` | 450 | Serveur de connexion |
| `game` | 5555 | Serveur de jeu |
| `zaap` | 8000 | API d'auth |
| `mariadb` | 3306 | Base `starloco_login` / `starloco_game` (volume Docker) |
| `redis` | 6379 | Cache |

Le client se lance avec `client-dofus-retro-1.39.8\Lancer Dofus Retro.bat`
(`resources\app\retroclient\Dofus.exe`, config dans `config.xml` : `127.0.0.1:450`).

## Commandes utiles

```bash
# Stack (depuis starloco-docker/)
./run.sh start | stop | restart | status | logs [service]
# ou : docker compose up -d / down / ps / logs -f game

# Reconstruire le jar custom du serveur de jeu (obligatoire après modif de starloco-game-custom/src)
docker run --rm -v "C:/Users/hugog/OneDrive/Bureau/code/dofus_server/starloco-game-custom:/project" -w /project gradle:8.5-jdk21 sh -c "apt-get update -qq && apt-get install -y -qq git >/dev/null 2>&1 && gradle jar --no-daemon -q"
copy starloco-game-custom\build\libs\game.jar starloco-docker\game\game-custom.jar
cd starloco-docker
docker compose build game
docker compose up -d game

# Régénérer la config des bots
cd starloco-docker/bot
node generate-bots.js
# puis redémarrer game (ou éditer via dofus-poto qui écrit bots.json)

# Tests du panneau d'admin (dans dofus-poto/, nécessite npm install)
npm test
```

Après un `docker compose build game`, vérifier les logs :
`docker logs game 2>&1 | Select-String "\[Bots\]|ready|Exception"`.
Le chargement complet prend ~45-70 s (scripts Lua + données).

## Bots Incarnam (`starloco-game-custom/src/org/starloco/locos/bot/BotManager.java`)

- Bots = acteurs virtuels, aucun compte réseau : paquets `GM` (type joueur),
  déplacements `GA<actionId>;1;<actorId>;<path>`, chat `cMK`, émotes `cS`, orientation `eD`.
- `bot/generate-bots.js` génère `bot/bots.json` : ~153 bots statiques, 24 voyageurs
  (dont 12 du « convoi Astrub » : départ [-2,3] → ligne y=3 → [7,4] → Astrub 7395,
  puis retour TP au départ), 14 conversations locales, 9 conversations canal Incarnam.
- Le générateur lit les transitions de cartes dans `starloco-game-custom/scripts/data/maps`
  (ne pas supprimer `scripts/`).
- **Le pathfinding natif StarLoco (`PathFinding.getShortestStringPathBetween`) est cassé**
  (renvoie toujours null sur ces cartes). `BotManager` utilise son propre BFS (`computePath`)
  avec encodage `a<case><dir><caseFinSegment>...` et durée = nb de pas × 200 ms.
- Les bots du convoi sont silencieux (`teleportBack`) et ne changent de carte qu'après
  avoir fini de marcher jusqu'à la cellule de sortie. Ne pas réintroduire de `GA0;1`
  (utiliser un `actionId` non nul comme pour les vrais joueurs).
- Hooks : `GameClient.sendExtraInformations()` (`onPlayerEnterMap`), `Main.start()` (`ensureStarted`).
- `starloco-game-custom/src/org/starloco/locos/bot/` et `kernel/ServerSettings.java` sont
  des ajouts locaux (pas dans StarLoco upstream).

## Réglages serveur

- `starloco-docker/bot/bots.json` : config des bots (écrite par dofus-poto, sauvegarde `.bak`).
- `starloco-docker/server-settings/server.json` : taux XP/drop/kamas/prospection/démarrage…
  appliqués à chaud par le serveur de jeu (lu via `SERVER_SETTINGS_PATH`) ; modifiable
  via dofus-poto ou à la main. Le serveur/panneau peut le réécrire (champ `updatedAt`).
- `starloco-docker/.env` : IP/nom/clé serveur, ports, taux par défaut (non versionné).
- `starloco-docker/secrets/` : secrets générés (non versionnés).
- La base de données vit dans le volume Docker `starloco-docker_mariadb_data`
  (initialisée par `starloco-docker/db-init/` au premier démarrage).

## Règles du dépôt

- Un seul dépôt git à la racine ; **ne jamais committer** `.env`, `secrets/`, le client,
  `game-custom.jar`, `node_modules`, `*.bak`, `logs/`, `backups/`, ni `client-dofus-retro-1.39.8/`.
- Le jar custom `starloco-docker/game/game-custom.jar` est ignoré par git mais **nécessaire**
  au build Docker (`game/Dockerfile` le copie) : le reconstruire si absent.
- Fichiers `.sh` en LF (`.gitattributes`), `.bat` en CRLF.
- Windows/PowerShell : préférer `bash` Git Bash pour `./run.sh` ; pour les scripts de clic
  DPI, utiliser `SetProcessDPIAware()` et des coordonnées physiques (écran 1920×1080).
- Le client par défaut est `client-dofus-retro-1.39.8` (allégé) ; `starloco-docker/web/dofus`
  (copie Electron du client dans le dépôt upstream) a été supprimé, ne pas le restaurer.
- Fichiers `README.md` (racine) et `starloco-docker/README.md` : garder à jour si
  l'architecture, les ports ou les commandes changent.
- Identité git locale : `hugog <hugog@localhost>`.
