# Serveur privé Dofus Retro 1.39.8 — Incarnam

Workspace regroupant le serveur de jeu, le panneau d'administration, les sources du serveur modifié et le client.

## Contenu

| Dossier | Rôle |
|---|---|
| `starloco-docker/` | Stack Docker : `mariadb`, `redis`, `login` (450), `game` (5555), `dofus-poto` (80), `web` legacy (8081), `zaap` (8000) |
| `starloco-game-custom/` | Sources du serveur de jeu (StarLoco-Game v1.0.6 + bots ambiants Incarnam + réglages à chaud) |
| `dofus-poto/` | Panneau d'administration web : bots, conversations, réglages serveur — http://localhost/ |
| `client-dofus-retro-1.39.8/` | Client de jeu 1.39.8 allégé (StandAlone) — lancer `Lancer Dofus Retro.bat` |

Non versionnés (voir `.gitignore`) : client, `.env`, `secrets/`, `node_modules`, builds, sauvegardes.

## Démarrage

```bash
cd starloco-docker
./run.sh start      # ou : docker compose up -d
./run.sh status
./run.sh stop
```

- Connexion jeu : `127.0.0.1:450` (client : `client-dofus-retro-1.39.8\Lancer Dofus Retro.bat`)
- Panneau d'administration : http://localhost/ (identifiants par défaut `admin` / `admin`, cf. `starloco-docker/.env`)
- Ancien portail / inscription : http://localhost:8081/?page=register
- API Zaap : http://localhost:8000

## Configuration

- `starloco-docker/.env` : IP/nom/clé du serveur, ports, taux par défaut.
- `starloco-docker/server-settings/server.json` : réglages appliqués à chaud (taux XP/drop/kamas, prospection, démarrage…), modifiables via dofus-poto ou directement dans le fichier.
- `starloco-docker/bot/bots.json` : bots, conversations et transitions de cartes. Généré par `starloco-docker/bot/generate-bots.js` (les scripts de cartes de `starloco-game-custom/scripts` servent au générateur).
- `starloco-docker/secrets/` : secrets générés au premier lancement (ne pas versionner).

## Reconstruire le jar du serveur de jeu

Après modification de `starloco-game-custom/src` :

```bash
docker run --rm -v "C:/Users/hugog/OneDrive/Bureau/code/dofus_server/starloco-game-custom:/project" -w /project gradle:8.5-jdk21 sh -c "apt-get update -qq && apt-get install -y -qq git >/dev/null 2>&1 && gradle jar --no-daemon -q"
copy starloco-game-custom\build\libs\game.jar starloco-docker\game\game-custom.jar
cd starloco-docker
docker compose build game
docker compose up -d game
```

## Régénérer les bots

```bash
cd starloco-docker/bot
node generate-bots.js
```

Puis redémarrer le service `game` (les réglages de `server.json` et `bots.json` sont rechargés par le serveur / le panneau).
