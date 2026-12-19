# Serveur privé Dofus Retro 1.39.8 — Incarnam

Workspace regroupant le serveur de jeu, le panneau d'administration, les sources du serveur modifié et le client.

## Contenu

| Dossier | Rôle |
|---|---|
| `starloco-docker/` | Stack Docker : `mariadb`, `redis`, `login` (450), `game` (5555), `dofus-poto` (80), `web` legacy (8081), `zaap` (8000) |
| `starloco-game-custom/` | Sources du serveur de jeu (StarLoco-Game v1.0.6 + bots ambiants Incarnam + réglages à chaud) |
| `dofus-poto/` | Panneau d'administration web : bots, conversations, réglages serveur, sorts — http://localhost/ |
| `client-dofus-retro-1.39.8/` | Client de jeu 1.39.8 allégé (StandAlone) — lancer `Lancer Dofus Retro.bat` |

Non versionnés (voir `.gitignore`) : client, `.env`, `secrets/`, `node_modules`, builds, sauvegardes.

## CI/CD et branches

- Branches : `main` (production, protégée), `develop` (intégration, protégée), `feature/*` / `fix/*` créées depuis `develop` et mergées par PR. Flux détaillé dans [CONTRIBUTING.md](CONTRIBUTING.md).
- CI GitHub Actions (`.github/workflows/ci.yml`) : tests `dofus-poto` (`npm test`, Node 22), validation `docker compose` (base et prod), build Gradle du jar custom (`game.jar`), build des images Docker `login`, `game`, `web`, `zaap`, `dofus-poto`.
- CD : sur push `develop` ou `main` et sur tag `v*`, les images sont construites et publiées sur GHCR (`ghcr.io/hugodujour/dofus-poto-<service>`, tags `develop`/`latest`/version semver/`sha-<court>`). Release : `git tag -a v1.2.0 -m "..." && git push origin v1.2.0`.
- Protection des branches (PR + checks obligatoires, pas de force-push) : commandes `gh`/API dans [.github/BRANCH_PROTECTION.md](.github/BRANCH_PROTECTION.md).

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
- `starloco-docker/server-settings/server.json` : réglages appliqués à chaud (taux XP/drop/kamas, prospection, démarrage…), modifiables via dofus-poto ou directement dans le fichier. La section `botChat` règle l'agent conversationnel des bots (Ollama local).
- **Agent conversationnel des bots (Ollama)** : quand un joueur parle sur la carte (ou chuchote à un bot), le bot nommé dans le message — sinon le dernier bot avec qui il discutait sur la même carte, même à distance, jamais depuis une autre carte, sinon le plus proche — répond en jouant son personnage et se souvient des échanges précédents avec ce joueur (`memoryTurns`, `memoryMinutes`). Prérequis sur la machine hôte : Ollama installé et exposé (`OLLAMA_HOST=0.0.0.0:11434` ou réglage « Expose Ollama on the network »), avec le modèle :
  ```powershell
  ollama pull gemma3:1b   # ~0,8 Go, bon en français, tourne 100 % en RAM/CPU
  ```
  Le conteneur `game` joint Ollama via `http://host.docker.internal:11434` (par défaut dans `server.json` → `botChat`). Vérifier avec `ollama list` et `curl http://localhost:11434/api/tags`, ou via le bouton « Tester la connexion Ollama » dans dofus-poto (page Serveur). Chaque bot peut aussi avoir ses propres `aiEnabled` (défaut `true`) et `aiPrompt` (instructions de personnalité, 500 caractères max) dans son formulaire. L'agent est actif/désactivable et réglable à chaud dans dofus-poto (page Serveur) : modèle (`gemma3:1b` par défaut), URL, délai de génération, cooldown, répartition GPU/RAM (`gpuLayers=0` = **100 % RAM/CPU, aucune VRAM** par défaut ; `99` = 100 % GPU), délai de réponse aléatoire 3–4 s avec minimum absolu 3 s (`replyDelayMinMs`/`replyDelayMaxMs`), longueur max des réponses, lignes de contexte, mémoire (échanges/durée), relances proactives, température et consignes supplémentaires. Les bots ne répondent pas aux simples « ok/merci/lol » et messages non adressés sans conversation active (`BotChatIntent` : salut, question, affirmation, acquittement) et peuvent répondre `[SILENCE]`. La page **Agent IA** de dofus-poto montre les statistiques, les conversations mémorisées/relations, les relances et permet de tester le modèle ou d'oublier une mémoire. Les bots retiennent la relation (`ami proche` → `hostile`) et une base de connaissances serveur est injectée (`starloco-docker/server-settings/bot-knowledge.json`). Ils peuvent aussi suivre un joueur (`suis-moi` / `stop`) et plusieurs bots nommés dans un message peuvent répondre ensemble. Sans Ollama, les réponses générées sont simplement ignorées (les phrases scriptées des bots continuent).
- **Compagnon / mercenaire (`/compagnon` ou `.compagnon`)** : invoque un compagnon Eniripsa Feu au même niveau que le joueur (stuff du guide Gamosaurus selon le niveau, IA de soin/buff/attaque), qui le suit et rejoint ses combats PvM/Dopeul à ses côtés ; un seul compagnon actif par joueur, `/compagnon stop` pour le renvoyer. Réglages à chaud dans `server.json` section `companion` (`companionEnabled`, `companionMaxActive`, `companionLevelOffset`, `companionAllowedClasses`), visibles dans dofus-poto (page Serveur).
- `starloco-docker/server-settings/spells-reload.json` : fichier sentinelle écrit par dofus-poto pour demander au serveur de jeu de recharger la table `sorts` à chaud et diffuser un message rouge aux joueurs ; `spells-lang-version.txt` mémorise la version du SWF de langue des sorts généré dynamiquement (générés automatiquement, non versionnés).
- `starloco-docker/bot/bots.json` : bots, conversations et transitions de cartes. Généré par `starloco-docker/bot/generate-bots.js` (les scripts de cartes de `starloco-game-custom/scripts` servent au générateur).
- `starloco-docker/server-settings/hdv-shop.json` : boutique automatique des HDV d'armes, d'équipements, de ressources et de métiers (tout au jet parfait, stock infini avec réapprovisionnement et prix par paliers de niveau + multiplicateurs type/PA-PM-PO-CC). Rechargé à chaud par le serveur de jeu. `hdvMaps` vide = tous les HDV accessibles ; `infiniteStock: true` = l'annonce reste en place après achat (le joueur reçoit une copie parfaitement identique) ; `sellerAccountId: 0` = les kamas des achats sont détruits (sinon crédités en banque du compte indiqué). Bouton « Réapprovisionner les HDV » dans dofus-poto ou `./run.sh reseed-hdv` pour recréer tout le stock à chaud.
- `starloco-docker/server-settings/hdv-price-overrides.json` : prix figés par template (issus de l'étude du marché historique : équipements/armes à 2× l'ancien prix moyen, ressources à 1,25×, Dofus et exceptions). Rechargé à chaud.
- `starloco-docker/db-init/05-hdv-shop.sql` : seed SQL de la boutique HDV (objets + annonces) exécuté à l'initialisation MariaDB ; après un reset de base/seed, réimportable tel quel ou remplaçable par le bouton/commande de réapprovisionnement.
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
