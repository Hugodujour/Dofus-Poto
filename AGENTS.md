# AGENTS.md — Serveur privé Dofus Retro 1.39.8 (Incarnam)

Guide pour les agents qui travaillent sur ce dépôt. Lire avant toute modification.

## Vue d'ensemble

| Dossier | Rôle |
|---|---|
| `starloco-docker/` | Stack Docker (point d'entrée : `docker compose` depuis ce dossier) |
| `starloco-game-custom/` | Sources du serveur de jeu (StarLoco-Game v1.0.6 + bots Incarnam + réglages à chaud) |
| `dofus-poto/` | Panneau d'administration Node.js/Express/EJS (remplace l'ancien `bot-admin`) — guide dédié : `dofus-poto/AGENTS.md` |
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
- `bot/generate-bots.js` génère `bot/bots.json` : **reset** — uniquement les bots fonctionnels
  (179 bots : 89 statiques — 13 pêcheurs, 11 paysans, 11 bûcherons, 15 marchands, 39 combattants —
  et 90 voyageurs, dont 12 du « convoi Astrub » : départ [-2,3] → ligne y=3 → [7,4] → Astrub
  7395, puis retour TP au départ). Les anciens bots ambiants qui discutaient, leurs
  conversations, phrases globales et salutations ont été supprimés
  (`conversations`/`incarnamConversations`/`phrases`/`greetings`/`incarnamMessages` vides, bots
  conservés silencieux hors agent IA).
- Le générateur lit les transitions de cartes dans `starloco-game-custom/scripts/data/maps`
  (ne pas supprimer `scripts/`).
- **Le pathfinding natif StarLoco (`PathFinding.getShortestStringPathBetween`) est cassé**
  (renvoie toujours null sur ces cartes). `BotManager` utilise son propre BFS (`computePath`)
  avec encodage `a<case><dir><caseFinSegment>...` et durée = nb de pas × 200 ms.
- Les bots du convoi sont silencieux (`teleportBack`) et ne changent de carte qu'après
  avoir fini de marcher jusqu'à la cellule de sortie. Ne pas réintroduire de `GA0;1`
  (utiliser un `actionId` non nul comme pour les vrais joueurs).
- Bots bûcherons `BrouceBoulgoure` (7387), `Copeau` (7388), `TroncSec` (7372) dans la forêt
  d'Astrub et `FendeurDeFrene` (10345 = 0,4), `CogneDur` (10346 = 0,5), `Rondin`
  (10347 = 1,5), `Fagotin` (10344 = 1,4), `BoisSec` (10343 = 2,4), `CoupeBois`
  (10348 = 2,5), `BrancheMorte` (10349 = 2,6), `TroncDroit` (10351 = 1,6) dans la forêt
  d'Incarnam : `lumberjack: true` dans `bots.json`. Ils ne coupent que du frêne (objet
  interactif 1) et peuvent couper **tous les frênes accessibles** de leur carte (plus de
  quota 1/3).
- Les bots récolteurs affichent l'arme de leur métier dans le paquet `GM` (canne à pêche 596,
  faux 577, hache 454) pour que le client joue la bonne animation de récolte.
- Bots paysans `JeanBle`, `Moissonneur`, `Faucheur`, `Gerbe`, `Epi`, `Chaume`,
  `Rateau`, `Sillon`, `Jachere`, `Laboureur`, `BleDOr` (champs de blé 10303/10306-10313) :
  `farmer: true` dans `bots.json`. Ils ne récoltent que du blé (objet 38 / skill 45) et
  peuvent récolter **tout le blé mûr** de la carte (plus de quota 1/3), en évitant seulement
  qu'un autre paysan vise la même cellule ; le blé repousse après 6-10 s.
- Bots combattants (39, pseudos de joueurs : `Aubin`, `Aymeric`, `Clotaire`, `Dagobert`,
  `Enguerrand`, `Firmin`, `Gauvain`, `Hardouin`, `Isabeau`, `Jaufre`, `Kael`, `Landry`,
  `Mathurin`, `Nolwenn`, `Oriane`, `Perceval`, `Tristan`, `Renaud`, `Gildas`, `Gautier`,
  `Ulysse`, `Léandre`, `Wandrille`, `Yann`, `Anselme`, `Alaric`, `Brice`, `Corentin`,
  `Doria`, `Eudes`, `Flavien`, `Grégoire`, `Hélène`, `Loup`, `Jocelyn`, `Katell`, `Loïc`,
  `Maël`, `Nolan`) sur chaque carte d'Incarnam ayant des monstres
  (`mobFighter: true` dans `bots.json`). Ils lancent un **vrai combat PVM**
  (`GameMap.startFightVersusMonstres` → `BotFighter`, un combattant joueur sans compte ni
  `GameClient`) contre un groupe existant : le drapeau de combat verrouillé (`Gc+`, `Gt`,
  `Go+A`/`Go+S` ; équipes verrouillées et `viewerOk=false`, `joinFight`/`joinAsSpectator`
  refusés) s'affiche 8 s sur la carte, puis le combat passe en actif 7 s avant que
  `Fight.endBotFight()` ne le termine (victoire du bot, sans XP/drops) et programme
  `spawnAfterBotFight()` (nouveau groupe 5 à 10 s après, au lieu du délai normal de 2 à 5 min). Le bot est effacé/réaffiché (`GM|-`/`GM|+`) et ne combat que si un
  joueur est sur la carte. `dofus-poto` préserve `mobFighter` et l'affiche « Combattant ».
- Bots marchands (mode marchand) `Gaspard` (10286, épicerie), `Lucien` (10302, armes, juste
  devant la taverne), `Mireille` (10302, équipements, devant le bâtiment voisin), `Marius`
  (10332, pêche), `Jeanne` (10307, ferme), `Barnabe` (10335, donjon), `Aldric` (10273,
  ressources), `Brutus` (3451 = Foire du Trool en [-9,-41], entrée du Gladiatrool : jetons
  d'entrée au Gladiatrool 12804 niveau 1 à 1 kama symbolique) :
  `merchant: true` + `merchantItems` (`[{templateId, quantity, price?}]`) dans
  `bots.json`. Toujours placés **en extérieur**, jamais dans un bâtiment/intérieur (garde-fou
  `Constant.isTaverne` dans `BotManager`). Ils sont affichés
  via `GAME_SEND_MERCHANT_LIST` (paquet `GM|~...` avec `-5`, pas de `GM|+` classique) et
  vendent en stock infini : `ER4` ouvre la boutique (`EL`), `EB` passe par
  `BotManager.buyFromMerchant` (objet au jet parfait, prix fixe ou `HdvShop.priceFor`).
  `ObjectTemplate.createDisplayItem` sert à l'affichage sans insertion en base ;
  `dofus-poto` conserve `merchant`/`merchantItems` lors de l'édition d'un bot.
  Marchands de Dofus (un seul Dofus par bot, prix `HdvShop.priceFor`) : `Amaury`
  (972 Cawotte), `Benoit` (737 Emeraude), `Cyril` (8072 Kaliptus) sur le zaap
  d'Astrub (7411) ; `Gauthier` (7754 Ocre), `Hugo` (694 Pourpre), `Isidore`
  (739 Turquoise), `Joachim` (6980 Vulbis) sur le zaap de Bonta (4263). Champs
  optionnels `merchantMessage` (placeholders `%item%`, `%itemName%`, `%price%`, `%pos%`,
  `%city%`, `%name%`), `merchantCity` (`Astrub`/`Bonta`, remplace `%city%`) et
  `merchantMessageIntervalSeconds` (défaut 120 s) : `tickMerchantAdvert` diffuse
  l'annonce dans le canal commerce (`cMK:`). `%item%` est remplacé par le marqueur `°0`
  et le paquet `cMK` porte en 4e champ `<templateId>!.`, ce qui affiche l'objet en gras et
  cliquable (viewer d'objet côté client Dofus Retro) ; `%pos%` est remplacé par `[x,y]`,
  que le client transforme automatiquement en lien cliquable vers la boussole.
  `%price%` est formaté lisiblement : `1000 kamas` (< 10 000), `10k`/`200k`, `1M`/`2.8M`.
- Hooks : `GameClient.sendExtraInformations()` (`onPlayerEnterMap`), `Main.start()` (`ensureStarted`).
- **Compagnon / mercenaire PNJ** (`/compagnon` ou `.compagnon`, `/compagnon stop` pour le renvoyer) :
  un seul compagnon actif par joueur, de **même niveau que le joueur** (borné 1–200, décalage
  réglable), visible comme acteur `GM` qui suit le joueur (`BotManager.tickCompanion`, BFS
  `computePath`) et rejoint ses combats **PVM/Dopeul au même camp** (`BotManager.attachCompanionToFight`
  appelé par `Fight.startFight`, combattant `CompanionFighter extends BotFighter` marqué comme
  invocation de secours pour ne pas bloquer la fin de combat/butin). Le 1er compagnon implémenté
  est l'**Eniripsa Feu** (`CompanionIA` : soins, Mot Stimulant/Prévention/Régénération, Flamiche /
  Mot Interdit) avec le stuff du guide Gamosaurus (paliers 20/43/60/92/135/158/199, jet parfait +
  bonus de panoplie, points en Intelligence jusqu'à 300 puis Vitalité). Réglages à chaud dans
  `server.json` section `companion` : `companionEnabled`, `companionMaxActive`,
  `companionLevelOffset`, `companionAllowedClasses` (IDs séparés par virgules, 7 = Eniripsa).
  Code : `bot/CompanionSettings.java`, `fight/CompanionFighter.java`, `fight/ia/type/CompanionIA.java`.
- `starloco-game-custom/src/org/starloco/locos/bot/` et `kernel/ServerSettings.java` sont
  des ajouts locaux (pas dans StarLoco upstream).

## Réglages serveur

- `starloco-docker/bot/bots.json` : config des bots (écrite par dofus-poto, sauvegarde `.bak`).
- `starloco-docker/server-settings/server.json` : taux XP/drop/kamas/prospection/démarrage…
  appliqués à chaud par le serveur de jeu (lu via `SERVER_SETTINGS_PATH`) ; modifiable
  via dofus-poto ou à la main. Le serveur/panneau peut le réécrire (champ `updatedAt`).
  La section `botChat` configure l'agent conversationnel des bots (Ollama local : `enabled`,
  `url`, `model`, `timeoutMs`, `cooldownMs`, `gpuLayers`, `replyDelayMinMs`, `replyDelayMaxMs`,
  `maxChars`, `contextLines`, `memoryTurns`, `memoryMinutes`, `followUpEnabled`,
  `followUpMinutes`, `temperature`, `extraPrompt`), appliquée à chaud par `BotChatAgent`
  via `ServerSettings`.
- **Agent conversationnel des bots** (`BotChatAgent.java`, hooké dans `BotManager.onPlayerChat` /
  `onPlayerPrivateMessage` depuis `GameClient.tchat`) : quand un joueur parle sur la carte
  (chat local ou canal Incarnam) ou chuchote à un bot, le bot nommé dans le message (sinon le
  dernier bot avec qui le joueur discutait sur la carte, sinon le plus proche) répond en jouant
  son personnage via un modèle local Ollama. Défaut : `gemma3:1b` sur
  `http://host.docker.internal:11434` (Ollama tourne sur la machine hôte ;
  `game` a `extra_hosts: host.docker.internal:host-gateway`). Exposer Ollama au réseau
  (`OLLAMA_HOST=0.0.0.0:11434` ou réglage « Expose Ollama au réseau ») puis
  `ollama pull gemma3:1b` (fallbacks : `llama3.2:3b`, `gemma3:4b`). **Tout en RAM** :
  `options.num_gpu` (`gpuLayers=0` dans `botChat`) force 0 couche GPU / 100 % CPU-RAM
  (aucune VRAM utilisée). `gemma3:1b` en CPU prend ~0,8 Go de RAM et répond en ~0,2–3 s
  selon le cache de prompt (testé : premier prompt long ~3,8 s, suivants ~0,2 s) ;
  `llama3.2:3b` et `gemma3:4b` en CPU sont trop lents (~7 s) pour la fenêtre 3–4 s.
  **Mémoire de conversation** :
  chaque paire (bot, joueur) garde ses `memoryTurns` derniers échanges (message joueur +
  réponse du bot) pendant `memoryMinutes` minutes, renvoyés au modèle dans l'historique
  `messages` pour poursuivre le fil ; `BotManager` privilégie aussi le dernier bot
  interlocuteur sur la carte (nommé ou conversation récente, sans limite de distance,
  mais jamais depuis une autre carte) quand le joueur ne renomme personne. Réponses asynchrones, filtrées (une ligne, sans `|`, longueur limitée), délai
  humain total aléatoire `replyDelayMinMs`–`replyDelayMaxMs` (3000–4000 ms par défaut,
  **minimum absolu 3000 ms imposé dans le code et le schéma**, mesuré depuis le message joueur), cooldown par bot, 4 requêtes max en parallèle,
  échecs silencieux journalisés au plus une fois toutes les 30 s. Si `enabled=false` ou
  Ollama absent, les bots gardent leurs phrases/conversations scriptées.
  **Filtre d'intention** (`BotChatIntent`) : classe chaque message en `ACK` (ok, merci,
  lol, emoji… → aucune réponse), `GREETING` (salut/bonjour… → réponse), `QUESTION`
  (`?` ou tournure interrogative → réponse), `STATEMENT` (réponse seulement si le bot est
  nommé ou s'il a une conversation récente < 3 min avec ce joueur, ou commande RP). Le
  prompt demande aussi au modèle de répondre `[SILENCE]` si rien ne mérite de réponse
  (cette réponse est ignorée).
  Contexte enrichi : activité du bot (`fisher`/`farmer`/`lumberjack`/`merchant`/voyageur),
  noms des autres bots et joueurs présents sur la carte, et instructions de personnalité
  optionnelles par bot (`aiPrompt`, 500 caractères max ; `aiEnabled: false` exclut le bot de
  l'agent). Quand un bot répond à un joueur sur sa carte, il s'arrête ~3 s et s'oriente vers
  lui (`pauseAndFace`). `dofus-poto` expose un bouton « Tester la connexion Ollama »
  (`POST /server/botchat/test`) et conserve `farmer`/`fisher`/`fishingCell`/`silent` lors de
  l'édition d'un bot.
  **Fonctionnalités avancées** :
  - persistance dans le volume partagé `starloco-docker/bot-chat/` (`BOT_CHAT_DATA_DIR=/data/bot-chat`
    côté `game` et `BOT_CHAT_DIR=/data/bot-chat` côté `dofus-poto`) : `bot-memory.json`
    (conversations + relation), `bot-chat-state.json` (état/stats pour l'admin) et
    `bot-chat-command.json` (ordres `forget` / `forget-all` écrits par dofus-poto, lus chaque
    seconde par le jeu). Fichiers JSON ignorés par git, dossier créé par compose.
  - relation/affinité par couple (bot, joueur) : `-100..+100`, libellé (`ami proche`,
    `sympathique`, `neutre`, `méfiant`, `hostile`) déduit d'un lexique positif/négatif et
    injecté dans le prompt avec une consigne de ton ; résumé automatique des échanges.
  - base de connaissances `starloco-docker/server-settings/bot-knowledge.json`
    (`BOT_KNOWLEDGE_PATH`, rechargée à chaud) + faits dynamiques (taux `Config.*`, boutiques
    des bots marchands) injectés dans le prompt via `BotKnowledge.lookup` et
    `BotManager.buildKnowledgeText`.
  - relances proactives : après une réponse sur carte, `BotChatAgent` programme une relance
    (`followUpEnabled`, `followUpMinutes`, une seule par échange) si le joueur est toujours
    sur la carte près du bot ; annulée si le joueur reparle ou si la mémoire expire.
  - multi-bots : jusqu'à 3 bots nommés dans un même message répondent (délais décalés de
    700 ms) ; commandes RP `suis-moi`/`viens avec moi`/`accompagne-moi` (suivi du joueur
    jusqu'à 3 min via BFS `tickFollow`) et `stop`/`arrête de me suivre`/`reste ici`.
  - page admin `dofus-poto` **Agent IA** (`/botchat`, `views/botchat/index.ejs`,
    `src/bot-chat.js`) : stats, conversations/mémoires actives, oubli individuel ou global,
    relances programmées, derniers échanges et test direct du modèle (`POST /botchat/test`).
- `starloco-docker/server-settings/hdv-shop.json` : boutique automatique des HDV
  d'armes, d'équipements, de ressources et de métiers (`HdvShop`, lu via
  `HDV_SHOP_CONFIG_PATH`, rechargé à chaud). Toutes les armes (`Constant.isTypeWeapon`),
  tous les équipements (types 1, 9, 10, 11, 16, 17, 23, 81, 82), toutes les ressources
  (types 15, 33-42, 46-71, 88, 95, 96, 98, 103-111) et les catégories spéciales des HDV
  de métiers (`includeMetierItems` : types 12, 13, 14, 18, 25, 26, 28, 43, 44, 45, 72,
  73, 74, 75, 76, 78, 83, 84, 86, 87, 93, 112, 116) sont mis en vente au jet parfait
  (`createNewItem(1, true)`) dans les HDV ciblés (par défaut tous les HDV accessibles
  ayant une catégorie correspondante, dans la limite de `lvlMax` si `respectLvlMax`),
  avec un réapprovisionnement périodique. Les types dynamiques (certificats de
  familier/monture, fantômes, objets vivants, pierres d'âme pleines) ne sont pas générés.
  Pricing dans `hdv-shop.json` : `pricing.points` / `pricing.resources.points` /
  `pricing.metier.points` (paliers niveau→prix, interpolation log-linéaire),
  `typeMultipliers`, `utilityMultipliers` (PA/PM/PO/CC), plancher `prixFloorMultiplier`
  sur `item_template.prix`, et grille de secours
  `base * niveau^levelExponent * perfectJetMultiplier`. Les prix figés issus de
  l'étude du marché historique sont dans `hdv-price-overrides.json` (relatif au
  dossier du fichier de config, rechargé à chaud, surchargeable par template id).
  `infiniteStock: true` (défaut) = stock infini : l'achat clone l'objet pour le joueur
  et laisse l'annonce en place (`BigStore.buyItem` + `BigStoreListing.infinite`).
  `sellerAccountId: 0` = compte fictif (kamas détruits à l'achat) ; ne pas mettre un
  compte joueur sans désactiver `cleanupObsoleteListings` (les annonces du compte
  vendeur dans les HDV ciblés sont gérées par la boutique).
  Réapprovisionnement complet à chaud : bouton « Réapprovisionner les HDV » de
  dofus-poto (`POST /hdv/reseed` → sentinelle `server-settings/hdv-reseed.json`) ou
  `./run.sh reseed-hdv`. Le seed SQL `starloco-docker/db-init/05-hdv-shop.sql`
  contient le stock complet pour un reset de base/seed (HdvShop reseed aussi
  automatiquement tout stock manquant au démarrage).
- `starloco-docker/.env` : IP/nom/clé serveur, ports, taux par défaut (non versionné).
- `starloco-docker/secrets/` : secrets générés (non versionnés).
- La base de données vit dans le volume Docker `starloco-docker_mariadb_data`
  (initialisée par `starloco-docker/db-init/` au premier démarrage).

## Règles du dépôt

- Branches : `main` (production protégée) et `develop` (intégration protégée) ; travailler sur
  `feature/*` ou `fix/*` depuis `develop` puis PR vers `develop` (voir `CONTRIBUTING.md`).
  CI/CD GitHub Actions à la racine `.github/workflows/ci.yml` : tests dofus-poto, validation
  compose, build du jar custom, puis build/push GHCR des images `login`, `game`, `web`, `zaap`,
  `dofus-poto` (push sur `develop`/`main` et tags `v*`). Protection des branches :
  `.github/BRANCH_PROTECTION.md`. Le jar custom n'est pas commité : la CI le reconstruit.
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
