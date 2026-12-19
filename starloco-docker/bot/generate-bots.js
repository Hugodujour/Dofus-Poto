/*
 * Generateur de bots.json pour le serveur StarLoco (Incarnam vivant).
 * Usage : node generate-bots.js
 * - Parse les transitions de cartes depuis les scripts Lua d'Incarnam
 * - Cree la liste des bots (statiques + voyageurs), les conversations et les pools de phrases
 */
const fs = require('fs');
const path = require('path');

const outFile = path.join(__dirname, 'bots.json');
const scriptsDir = path.join(__dirname, '..', '..', 'starloco-game-custom', 'scripts', 'data', 'maps', 'incarnam');

// ---------------------------------------------------------------------------
// 1. Transitions de cartes (moveEndTeleport) depuis les scripts Lua
// ---------------------------------------------------------------------------
const mapsScriptsRoot = path.join(__dirname, '..', '..', 'starloco-game-custom', 'scripts', 'data', 'maps');
const incarnamMaps = new Set();
const travelEdges = {};
const processedFiles = new Set();

function parseEdgesFile(file, from) {
  if (processedFiles.has(file)) return;
  processedFiles.add(file);
  const txt = fs.readFileSync(file, 'utf8');
  const re = /\[(\d+)\]\s*=\s*moveEndTeleport\(\s*(\d+)\s*,\s*(\d+)\s*\)/g;
  let m;
  while ((m = re.exec(txt))) {
    const list = (travelEdges[from] = travelEdges[from] || []);
    const cell = +m[1], to = +m[2], toCell = +m[3];
    if (!list.some(e => e.cell === cell && e.to === to && e.toCell === toCell)) {
      list.push({ cell, to, toCell });
    }
  }
}

function findMapScript(mapId) {
  const stack = [mapsScriptsRoot];
  while (stack.length) {
    const dir = stack.pop();
    for (const ent of fs.readdirSync(dir, { withFileTypes: true })) {
      const full = path.join(dir, ent.name);
      if (ent.isDirectory()) stack.push(full);
      else if (ent.name.startsWith(mapId + '_') && ent.name.endsWith('.lua')) return full;
    }
  }
  return null;
}

for (const f of fs.readdirSync(scriptsDir).filter(f => f.endsWith('.lua'))) {
  const from = parseInt(f.split('_')[0], 10);
  if (!Number.isFinite(from)) continue;
  incarnamMaps.add(from);
  parseEdgesFile(path.join(scriptsDir, f), from);
}
// Cartes hors dossier incarnam mais traversee par le convoi vers Astrub
const EXTRA_EDGE_SOURCES = [10297, 10317, 7395];
for (const id of EXTRA_EDGE_SOURCES) {
  const f = findMapScript(id);
  if (f) parseEdgesFile(f, id);
}
const ALLOWED_EDGE_TARGETS = new Set([...incarnamMaps, 10297, 10317, 7395]);
for (const from of Object.keys(travelEdges)) {
  travelEdges[from] = travelEdges[from].filter(e => ALLOWED_EDGE_TARGETS.has(e.to));
  if (!travelEdges[from].length) delete travelEdges[from];
}
const hasEdge = (from, to) => (travelEdges[from] || []).some(e => e.to === to);

// ---------------------------------------------------------------------------
// 1bis. Tous les zaaps (map.zaapCell) et leurs vraies sorties de carte
// ---------------------------------------------------------------------------
const allMapLuaFiles = [];
(function collectMapScripts(dir) {
  for (const ent of fs.readdirSync(dir, { withFileTypes: true })) {
    const full = path.join(dir, ent.name);
    if (ent.isDirectory()) collectMapScripts(full);
    else if (ent.name.endsWith('.lua')) allMapLuaFiles.push(full);
  }
})(mapsScriptsRoot);

const zaapMaps = [];
for (const file of allMapLuaFiles) {
  const txt = fs.readFileSync(file, 'utf8');
  const zm = txt.match(/map\.zaapCell\s*=\s*(\d+)/);
  if (!zm) continue;
  const idMatch = path.basename(file).match(/^(\d+)_/);
  if (!idMatch) continue;
  const id = +idMatch[1];
  parseEdgesFile(file, id);
  zaapMaps.push({ id, zaapCell: +zm[1] });
}
zaapMaps.sort((a, b) => a.id - b.id);

// ---------------------------------------------------------------------------
// 2. RNG deterministe + helpers
// ---------------------------------------------------------------------------
function mulberry32(seed) {
  return function () {
    let t = (seed += 0x6d2b79f5);
    t = Math.imul(t ^ (t >>> 15), t | 1);
    t ^= t + Math.imul(t ^ (t >>> 7), t | 61);
    return ((t ^ (t >>> 14)) >>> 0) / 4294967296;
  };
}
const rng = mulberry32(20261217);
const randInt = (min, max) => min + Math.floor(rng() * (max - min + 1));
const pick = arr => arr[Math.floor(rng() * arr.length)];

const PALETTE = ['e8b06a','f5c542','d94f70','8b4513','2e8b57','4169e1','9370db','ff8c00','dc143c','4682b4','cd853f','20b2aa','ff69b4','6b8e23','daa520','708090','b22222','3cb371','ffa07a','dda0dd','40e0d0','f4a460','7fffd4','ff6347','c71585','556b2f','1e90ff','ffd700','8fbc8f','bc8f8f'];
const randColors = () => {
  const c = [];
  for (let i = 0; i < 3; i++) c.push(pick(PALETTE));
  return c;
};

// ---------------------------------------------------------------------------
// 3. Archetypes : pools de phrases (chat de carte)
// ---------------------------------------------------------------------------
const POOLS = {
  noob: [
    "C'est où qu'on trouve les Tofus ?",
    "Comment on fait pour aller à Astrub ?",
    "Pourquoi je gagne pas d'XP ?",
    "Quelqu'un peut m'aider ?",
    "J'ai même pas encore de familier...",
    "Comment on monte un métier ?",
    "C'est quoi le meilleur stuff pour débuter ?",
    "Je me suis fait tuer par un Bouftou, c'est normal ?"
  ],
  vet: [
    "J'ai farmé ce coin pendant des heures.",
    "À l'époque, Incarnam était plein de monde.",
    "Un jour, je retournerai à Astrub.",
    "La patience est la clé du drop.",
    "J'ai vu passer tellement de noobs ici...",
    "Le vrai stuff, ça se mérite.",
    "Encore quelques niveaux et je quitte Incarnam."
  ],
  merchant: [
    "Vendez vos queues de Bouftou, j'achète !",
    "Bon prix aujourd'hui seulement !",
    "Qui veut acheter des potions ?",
    "J'achète tout, même les cailloux.",
    "Affaires, affaires ! Qui veut faire des affaires ?",
    "Qualité garantie, prix imbattable !",
    "Je rachète vos drops au meilleur prix du village."
  ],
  hunter: [
    "Approchez pas, je traque le Bouftou Royal.",
    "Encore raté ce drop...",
    "Un Bouftou de plus au tableau !",
    "J'ai entendu un grognement par ici.",
    "La chasse, c'est toute ma vie.",
    "Celui-là, il va pas faire long feu.",
    "Vous avez vu un gros Bouftou avec une couronne ?"
  ],
  guard: [
    "Circulez, rien à signaler.",
    "Restez prudents dans les champs.",
    "Je patrouille, tout va bien.",
    "Signalez-moi tout comportement suspect.",
    "Rien ne m'échappe sur cette carte.",
    "Ordre et sécurité sur Incarnam !"
  ],
  bard: [
    "♪ Lala la ♪",
    "Écoutez ma nouvelle chanson !",
    "♪ Incarnam, terre de mes amours ♪",
    "Qui veut un couplet dédié ?",
    "♪ Un petit Bouftou dans les champs ♪",
    "La musique adoucit les moeurs... et les drops."
  ],
  cook: [
    "Ça sent bon le Bouftou grillé ?",
    "Qui veut goûter ma soupe ?",
    "Il me manque des choux pour la recette.",
    "Un bon petit plat et hop !",
    "La cuisine, c'est comme la magie, mais en meilleur.",
    "Aujourd'hui, spécialité aux queues de Bouftou !"
  ],
  farmer: [
    "La récolte a été bonne cette année.",
    "Quelqu'un a vu mon épouvantail ?",
    "Le blé pousse bien ici.",
    "Il faut que je retourne aux champs.",
    "La terre d'Incarnam est généreuse.",
    "Encore une journée de labour qui commence."
  ],
  mage: [
    "Les arcanes d'Incarnam sont fascinants.",
    "Je médite sur les énergies.",
    "Ne touchez pas à mon grimoire.",
    "Le savoir est une arme.",
    "Les étoiles m'ont parlé cette nuit.",
    "Un sort bien lancé vaut mieux que trois coups d'épée."
  ],
  tourist: [
    "C'est beau par ici !",
    "Je cherche la sortie d'Incarnam...",
    "Où est le guide touristique ?",
    "Tu peux me prendre en photo ?",
    "Il paraît qu'il y a un donjon pas loin !",
    "J'adore l'odeur des champs le matin."
  ],
  adventurer: [
    "Qui veut faire le donjon ?",
    "Mon objectif : niveau 20 !",
    "Encore un peu de farm et on y est.",
    "Prêt pour l'aventure !",
    "Un groupe de quatre et on fonce !",
    "Ce soir, on aura la peau du Bouftou Royal !"
  ],
  collector: [
    "J'ai déjà 300 queues de Bouftou.",
    "Ma collection s'agrandit !",
    "Il me manque juste un œuf de Tofu.",
    "Le drop, c'est la vie.",
    "Chaque objet compte, même le plus petit.",
    "Un jour, ma collection vaudra une fortune !"
  ],
  dark: [
    "Les ténèbres m'enveloppent...",
    "Personne ne comprend ma noirceur.",
    "La nuit est mon amie.",
    "Je suis l'ombre qui plane sur Incarnam.",
    "Mon cœur est aussi froid que la pierre.",
    "Même le vent murmure mon nom..."
  ],
  healer: [
    "Besoin de soins ? J'ai ce qu'il faut !",
    "N'oubliez pas de récupérer vos points de vie.",
    "Les blessés, par ici !",
    "Un petit sort de soin et ça repart.",
    "Faites attention à vous dans les champs.",
    "La santé avant tout !"
  ],
  glutton: [
    "Qui a dit qu'on ne pouvait pas manger un Tofu ?",
    "J'ai le ventre qui gargouille...",
    "Encore une brochette !",
    "Un bon repas, c'est sacré.",
    "Est-ce que quelqu'un a du pain ?",
    "Je mangerais bien un Bouftou entier."
  ],
  lumberjack: [
    "Je ne coupe que du frêne, et jamais plus d'un tiers des arbres !",
    "Ce frêne est bien droit, je le prends.",
    "Il faut laisser la forêt respirer.",
    "Un bon bûcheron respecte les quotas.",
    "Encore un petit frêne et je m'arrête là.",
    "Les autres arbres, je les laisse pousser."
  ]
};

const GENERIC_PHRASES = [
  "Salut tout le monde !",
  "Il y a quelqu'un ?",
  "Bon farm à tous !",
  "Quelqu'un veut faire un groupe ?",
  "GG les gars !",
  "J'adore ce serveur, il y a du monde partout !",
  "Vous savez où est le zaap le plus proche ?",
  "Vivement ce soir, je sens que je vais drop !"
];

// ---------------------------------------------------------------------------
// 4. Bots cles (ceux qui ont un role dans les conversations)
// ---------------------------------------------------------------------------
const BOTS = [];
const usedNames = new Set();
const byName = new Map();

function addBot(def) {
  if (usedNames.has(def.name)) throw new Error('Nom en double : ' + def.name);
  usedNames.add(def.name);
  const b = Object.assign({
    breed: randInt(1, 12),
    sex: randInt(0, 1),
    level: randInt(3, 25),
    colors: randColors()
  }, def);
  BOTS.push(b);
  byName.set(b.name, b);
  return b;
}

function key(name, mapId, breed, sex, level, pools, extra = {}) {
  return addBot(Object.assign({ name, mapId, breed, sex, level, phases: null, pools, colors: randColors() }, extra));
}

const CLASS_GREETINGS = [
  "Bienvenue #name ! Prêt(e) pour l'aventure ?",
  "Salut #name ! Bon courage sur Incarnam !",
  "Hey #name ! Tu veux devenir une légende ?",
  "Coucou #name ! N'oublie pas de visiter le village !"
];

// --- 10286 : village principal ---
key('Toto', 10286, 8, 0, 12, ['adventurer', 'vet'], { phrases: ["Les amis ! J'ai encore une histoire incroyable à vous raconter.", "Qui veut voir ma collection de trophées de Bouftou ?"] });
key('Chouquette', 10286, 7, 1, 14, ['healer'], { phrases: ["Si vous êtes blessés, venez me voir !", "Toto, arrête de raconter n'importe quoi..."] });
key('Picsou', 10286, 3, 0, 25, ['merchant'], { phrases: ["Les affaires avant tout !", "Qui a dit que j'étais radin ?"] });
key('Bilbo', 10286, 12, 0, 9, ['tourist'], { phrases: ["Je cherche le meilleur coin pour pique-niquer.", "Quelqu'un sait où se trouve la sortie d'Incarnam ?"] });
key('MamieGratin', 10286, 3, 1, 22, ['cook'], { phrases: ["Qui veut goûter ma tarte aux queues de Bouftou ?", "De mon temps, les Tofus étaient plus polis !"] });

// --- 10282 ---
key('Kirikou', 10282, 4, 0, 9, ['dark', 'adventurer'], { phrases: ["Les Srams sont les meilleurs, c'est scientifique.", "Personne ne me voit venir... sauf quand je rate mon sort."] });
key('Naruto59', 10282, 8, 0, 21, ['adventurer'], { phrases: ["Un Iop bien stuffé, ça nettoie tout !", "Qui veut tester ma nouvelle épée ?"] });
key('Fripouille', 10282, 6, 0, 8, ['collector'], { phrases: ["J'ai un flair légendaire pour les drops !", "Qui veut parier sur mon prochain drop ?"] });

// --- 10277 ---
key('Xx_DarkTofu_xX', 10277, 9, 0, 17, ['dark'], { phrases: ["Les ténèbres m'appellent...", "Mon regard sombre suffit à faire fuir les Tofus."] });
key('Loulou', 10277, 10, 1, 11, ['bard'], { phrases: ["♪ Lala la ♪", "J'ai cueilli des fleurs pour tout le monde !"] });

// --- 10278 ---
key('Cocotte', 10278, 2, 1, 13, ['farmer', 'healer'], { phrases: ["Mon Tofu est le plus mignon de tout Incarnam !", "Vous avez vu mon Tofu ?"] });
key('Mimi', 10278, 6, 1, 9, ['glutton'], { phrases: ["Un Tofu, ça se mange ?", "J'ai faim..."] });
key('Roro', 10278, 8, 0, 13, ['guard'], { phrases: ["Restez prudents dans les champs.", "Je surveille le coin, pas touche aux Tofus !"] });

// --- 10290 ---
key('GrosBedo', 10290, 11, 0, 20, ['glutton'], { phrases: ["Qui a piqué mes brochettes ?!", "Un Sacrieur affamé est un Sacrieur dangereux."] });
key('Poupette', 10290, 10, 1, 15, ['cook'], { phrases: ["La cuisine, c'est comme la magie, mais en meilleur.", "Qui veut goûter ma nouvelle recette ?"] });
key('Chips', 10290, 2, 0, 8, ['noob'], { phrases: ["C'est où qu'on trouve des Tofus ?", "J'ai même pas encore de familier..."] });
key('Gargamel', 10290, 3, 0, 19, ['mage'], { phrases: ["Ma potion est presque prête...", "Ne touchez pas à mes fioles !"] });

// --- 10293 / 10301 / 10312 ---
key('Zizou', 10293, 5, 0, 16, ['mage'], { phrases: ["Les étoiles m'ont parlé cette nuit.", "Un sort bien lancé vaut mieux que trois coups d'épée."] });
key('BouftouKing', 10312, 12, 0, 14, ['hunter'], { phrases: ["Chut ! Le Bouftou Royal est tout près...", "Un jour, je le mettrai sur ma tête !"] });
key('Lapinou', 10312, 10, 0, 11, ['noob', 'tourist'], { phrases: ["C'est quoi ce gros Bouftou là-bas ?", "Il broute vraiment très fort..." ] });

// --- 10302 ---
key('Ninou', 10302, 11, 1, 19, ['adventurer'], { phrases: ["Qui veut faire le donjon ?", "Un groupe de quatre et on fonce !"] });
key('Zaza', 10302, 5, 1, 15, ['mage', 'noob'], { phrases: ["Moi je fais des ralentissements... et parfois je fuis.", "Je suis niveau 15, faut pas trop m'en demander."] });
key('Gandalf', 10302, 1, 0, 30, ['mage', 'vet'], { phrases: ["Je peux soigner. Enfin, théoriquement.", "Mes boules de feu ont un sens de l'humour très développé."] });
key('Legolas', 10302, 9, 0, 24, ['hunter'], { phrases: ["Je vise les yeux des monstres.", "Un Crâ qui tire de loin, ça vous va ?"] });

// --- 10342 ---
key('Roudoudou', 10342, 10, 0, 7, ['collector'], { phrases: ["Ça y est, j'ai drop ma centième queue de Bouftou !", "Ma collection s'agrandit !"] });
key('Chocolat', 10342, 3, 1, 17, ['farmer'], { phrases: ["La récolte a été bonne cette année.", "Le blé pousse bien ici."] });
key('Poulette', 10342, 7, 1, 10, ['healer'], { phrases: ["Besoin de soins ? J'ai ce qu'il faut !", "Celui qui a le plus de chance au drop, ça se voit sur sa tête."] });

// --- 10335 ---
key('Conan', 10335, 8, 0, 26, ['adventurer'], { phrases: ["On entre et on tape tout ce qui bouge !", "Le donjon d'Incarnam, c'est de la rigolade."] });
key('Xena', 10335, 11, 1, 24, ['guard'], { phrases: ["Je peux tanker. Mais il me faut un soigneur.", "J'ai déjà dû traîner Conan jusqu'au zaap."] });
key('Merlin', 10335, 7, 0, 28, ['mage'], { phrases: ["Attends Conan, on n'a pas de plan !", "Il nous manque un soigneur... et des potions."] });

// --- Salles de depart de classe ---
const classRooms = {
  10276: 'Doudou', 10279: 'Cracotte', 10283: 'Bibiche', 10284: 'Toudou',
  10285: 'FeeClochette', 10289: 'Coco', 10292: 'Moustic', 10294: 'Pistache',
  10296: 'Zebulon', 10298: 'Noisette', 10299: 'Prune', 10300: 'Sylvain'
};
let ci = 0;
for (const [mapId, name] of Object.entries(classRooms)) {
  const greetings = [CLASS_GREETINGS[ci % CLASS_GREETINGS.length], CLASS_GREETINGS[(ci + 1) % CLASS_GREETINGS.length]];
  ci++;
  key(name, +mapId, randInt(1, 12), randInt(0, 1), randInt(8, 22), ['healer', 'adventurer'], { greetings });
}

// ---------------------------------------------------------------------------
// Convoi vers Astrub : apparait en [-2,3] (10273), traverse tout droit la ligne y=3
// ([0,3] -> [6,3]) puis [7,4] et arrive a Astrub (7395), ou il est renvoye au depart.
// ---------------------------------------------------------------------------
const CONVOY_ROUTE = [10273, 10337, 10258, 10295, 10297, 10301, 10302, 10312, 10313, 10314, 10317, 10318, 7395];
for (let i = 0; i < CONVOY_ROUTE.length - 1; i++) {
  if (!hasEdge(CONVOY_ROUTE[i], CONVOY_ROUTE[i + 1])) {
    throw new Error(`Convoi : pas de transition ${CONVOY_ROUTE[i]} -> ${CONVOY_ROUTE[i + 1]}`);
  }
}
const CONVOY_BOTS = [
  { name: 'Marco', breed: 8, sex: 0, level: 14, phrases: [
    "Direction Astrub ! On y est presque !",
    "Qui sait ce qui nous attend à Astrub ?",
    "J'ai entendu dire qu'il y avait un grand donjon là-bas.",
    "Tout droit, les amis, tout droit !"
  ]},
  { name: 'Polo', breed: 12, sex: 0, level: 16, phrases: [
    "J'ai mon sac, mes kamas, et un stock de bière. En route !",
    "Astrub, nous voilà !",
    "Quelqu'un sait combien de cartes il reste ?",
    "Le lac est joli, mais on n'a pas le temps de s'arrêter !"
  ]},
  { name: 'Jojo', breed: 6, sex: 0, level: 10, phrases: [
    "Le voyage, c'est toujours une aventure !",
    "J'espère qu'il y a du monde à Astrub.",
    "On prend la route du lac, c'est plus joli.",
    "Encore une carte de traversée !"
  ]},
  { name: 'Lili', breed: 7, sex: 1, level: 13, phrases: [
    "Si quelqu'un est blessé en chemin, appelez-moi !",
    "C'est long Astrub... On y est bientôt ?",
    "Restez groupés, on ne sait jamais.",
    "Un petit soin et on repart !"
  ]},
  { name: 'Tata', breed: 3, sex: 1, level: 22, phrases: [
    "À Astrub, je vais ouvrir ma boutique !",
    "J'ai emporté 500 kamas pour le voyage, pas un de plus.",
    "Le premier arrivé paie la tournée !",
    "Vous croyez que les affaires marchent à Astrub ?"
  ]},
  { name: 'Nono', breed: 10, sex: 0, level: 11, phrases: [
    "J'ai dit au revoir à mes Tofus... Ils vont me manquer.",
    "Astrub, c'est loin d'Incarnam ?",
    "Vous croyez qu'il y a des arbres là-bas ?",
    "On traverse, on traverse, et toujours pas arrivés !"
  ]},
  { name: 'Dede', breed: 11, sex: 0, level: 18, phrases: [
    "Moins on traîne, plus vite on tape du monstre à Astrub !",
    "Avancez, bande de mollassons !",
    "Un bon Sacrieur ne recule jamais... sauf pour manger.",
    "Les portes d'Astrub, c'est par ici !"
  ]},
  { name: 'Gégé', breed: 9, sex: 0, level: 15, phrases: [
    "Je couvre l'arrière-garde, avancez.",
    "C'est bien calme par ici.",
    "J'ai repéré un truc bizarre derrière nous... non, rien.",
    "Encore quelques cartes et on y est."
  ]},
  { name: 'Momo', breed: 4, sex: 0, level: 9, phrases: [
    "Je suis invisible, continuez sans moi... non, je rigole.",
    "À Astrub, je deviendrai le plus grand voleur de l'histoire !",
    "Chut, je médite sur mon avenir.",
    "On se dépêche, j'ai un mauvais pressentiment."
  ]},
  { name: 'Zozo', breed: 5, sex: 0, level: 17, phrases: [
    "Le temps presse, en route pour Astrub !",
    "J'ai calculé l'itinéraire : tout droit jusqu'au lac, puis à droite.",
    "Encore quelques cartes et nous y sommes.",
    "Le temps, c'est comme les kamas : ça se perd vite."
  ]},
  { name: 'Fafa', breed: 2, sex: 1, level: 12, phrases: [
    "Mon Bouftou m'attend à Astrub... enfin, j'espère.",
    "Courage les amis !",
    "Qui veut porter mon sac ?",
    "On y est presque, je le sens !"
  ]},
  { name: 'Rara', breed: 1, sex: 1, level: 19, phrases: [
    "Un bon bouclier ne fait jamais de mal sur la route.",
    "Protégez les plus faibles, on avance ensemble !",
    "Astrub ! Astrub !",
    "Le village d'Incarnam est déjà derrière nous."
  ]}
];
CONVOY_BOTS.forEach((c, i) => {
  const convoyBot = Object.assign({
    traveler: true,
    teleportBack: true,
    route: CONVOY_ROUTE.slice(),
    cell: i % 2 === 0 ? 376 : 276,
    returnCell: i % 2 === 0 ? 376 : 276,
    dwellMinMs: 150,
    dwellMaxMs: 500,
    startIndex: i % (CONVOY_ROUTE.length - 1),
    pools: []
  }, c);
  // Les membres du convoi sont silencieux et courent de carte en carte
  convoyBot.phrases = [];
  addBot(convoyBot);
});

// ---------------------------------------------------------------------------
// 5. Remplissage des cartes avec des bots "de fond"
// ---------------------------------------------------------------------------
const SPECIAL_COUNTS = {
  10286: 5, 10282: 4, 10277: 3, 10278: 3, 10280: 3, 10281: 3, 10287: 3, 10288: 3,
  10290: 4, 10293: 3, 10295: 3, 10301: 4, 10302: 4, 10335: 3
};
const CLASS_ROOM_IDS = new Set(Object.keys(classRooms).map(Number));

const staticCountByMap = {};
let totalStatic = 0;
for (const id of incarnamMaps) {
  let count;
  if (CLASS_ROOM_IDS.has(id)) count = 1;
  else if (SPECIAL_COUNTS[id] != null) count = SPECIAL_COUNTS[id];
  else count = 2;
  staticCountByMap[id] = count;
  totalStatic += count;
}

// quantite de bots cles deja places par carte
const keyCountByMap = {};
for (const b of BOTS) keyCountByMap[b.mapId] = (keyCountByMap[b.mapId] || 0) + 1;

// pool de noms
const NAME_POOL = [
  'Grominet','Canaille','Balthazar','Fantomas','Lagaffe','Spirou','Milou','Haddock','Tournesol','Kangourou',
  'Patapouf','Boudin','Saucisse','Merguez','Chipolata','Cassoulet','Tartiflette','Raclette','Fondue','Choucroute',
  'Capitaine','Moussaillon','Flibustier','Corsaire','Bandit','Sherif','Justicier','Vengeur','Sauveur','Champion',
  'Challenger','BgDu62','Kikoo','Lolilol','MdrXptdr','Oklm','Wesh','YoYo','Coucou','Pantoufle',
  'Chaussette','Chausson','Mouchoir','Camembert','Roquefort','Baguette','Croissant','Saucisson','Coccinelle','Libellule',
  'Poussin','Choupinet','Louloute','Pikachu','Dracaufeu','Ronflex','Evoli','Magicarpe','Tortank','Racaillou',
  'Saroumane','Gimli','Boromir','Sauron','Gollum','Dobby','Hagrid','Voldemort','Hermione','RonWeasley',
  'Luke','Leia','Yoda','Chewbacca','DarkVador','JeanMiche','Brigitte','Jessica62','Cindy','Brandon',
  'Dylan','Mathis','Enzo','Lea','Chloe','Manon','Camille','Julie','Maxime','Antoine',
  'Guillaume','Alexandre','Clement','Romain','Florian','Quentin','Bastien','Thibault','Pierrick','Yannick',
  'Cedric','Damien','Fabien','Julien','Lilian','Mickael','Nicolas','Olivier','Pascal','Remi',
  'Sebastien','Thomas','Valentin','William','Xavier','Yohan','Zacharie','Arthur','Bernard','Charles',
  'Didier','Etienne','Francis','Georges','Henri','Igor','Jacques','Karim','Laurent','Marcel',
  'Norbert','Octave','Patrick','Raymond','Serge','Theo','Ursule','Victor','Wanda','Yvette',
  'Zoe','Bernadette','Ginette','Simone','Suzanne','Micheline','Jacqueline','Paulette','Colette','Odette',
  'Georgette','Henriette','Lucienne','Marguerite','Albert','Raymonde','Annie','Denise','Gisele','Huguette',
  'Monique','Nicole','Solange','Therese','Yvonne','Krokmou','Bibounde','Chocolatine','Praline','Nougatine',
  'Caramel','Vanille','Framboise','Myrtille','Cassis','Grenadine','Menthe','Reglisse','Guimauve','Nougat',
  'Calisson','Madelon','Flan','Clafoutis','Beignet','Churros','Brioche','Cannelé','Creme','Meringue'
].filter(n => !usedNames.has(n));

const SYL_A = ['Kro','Mou','Tou','Dou','Pi','Zé','No','Mi','Lou','Cha','Ton','Fri','Pon','Bou','Bi','Rou','Qui','Fla','Gri','Pou','Pin','Ziz','Tat','Loul','Nou','Co','Net','To','Ro','Sa','Do','Du','Ma','Li','Ka','Zo','Fri','Bri','Cho','Pral','Va','Ni','Ca'];
const SYL_B = ['kou','mou','tou','dou','kou','nette','ton','lou','bi','che','rou','pin','zou','nou','dou','mi','ne','sa','dou','ro','no','ri','ka','zo'];
function generatedName() {
  for (let i = 0; i < 5000; i++) {
    const n = pick(SYL_A) + pick(SYL_B);
    if (!usedNames.has(n) && !NAME_POOL.includes(n)) return n;
  }
  return 'Bot' + randInt(1000, 999999);
}
function nextName() {
  while (NAME_POOL.length) {
    const n = NAME_POOL.splice(randInt(0, NAME_POOL.length - 1), 1)[0];
    if (!usedNames.has(n)) return n;
  }
  return generatedName();
}

const FILLER_POOLS = ['noob','vet','merchant','hunter','guard','bard','cook','farmer','mage','tourist','adventurer','collector','healer','glutton'];
const MAP_ORDER = [...incarnamMaps].sort((a, b) => a - b);

for (const mapId of MAP_ORDER) {
  const missing = (staticCountByMap[mapId] || 0) - (keyCountByMap[mapId] || 0);
  for (let i = 0; i < missing; i++) {
    const name = nextName();
    const mainPool = pick(FILLER_POOLS);
    const secondPool = rng() < 0.35 ? pick(FILLER_POOLS) : null;
    const levels = [3, 5, 8, 10, 12, 15, 18, 20, 24, 28];
    addBot({
      name, mapId,
      breed: randInt(1, 12), sex: randInt(0, 1), level: pick(levels),
      colors: randColors(),
      pools: secondPool && secondPool !== mainPool ? [mainPool, secondPool] : [mainPool]
    });
  }
}

// ---------------------------------------------------------------------------
// 6. Bots voyageurs (changement de carte)
// ---------------------------------------------------------------------------
const TRAVELERS = [
  {
    name: 'Facteur', breed: 5, sex: 0, level: 16, colors: randColors(),
    route: [10286, 10277, 10278, 10282],
    phrases: ["Courrier pour le village !", "Une lettre pour Picsou, comme d'habitude.", "Tournée du jour : Incarnam au complet !", "Même pas peur des Bouftous, j'ai un colis urgent."]
  },
  {
    name: 'Frodon', breed: 10, sex: 0, level: 22, colors: randColors(),
    route: [10286, 10287, 10288, 10295, 10345, 10346, 10347, 10348, 10343, 10301, 10302, 10293, 10281, 10280, 10278, 10277],
    phrases: ["Le pèlerinage continue...", "Encore une carte à traverser.", "Marcher, toujours marcher.", "Le mont Gundabad est encore loin."]
  },
  {
    name: 'SamGamegie', breed: 3, sex: 0, level: 20, colors: randColors(),
    route: [10286, 10287, 10288, 10295, 10345, 10346, 10347, 10348, 10343, 10301, 10302, 10293, 10281, 10280, 10278, 10277],
    phrases: ["Frodon, attends-moi !", "T'as pensé à prendre des provisions ?", "Je crois qu'on est perdus...", "C'est bien beau, par ici."]
  },
  {
    name: 'Gaston', breed: 12, sex: 0, level: 11, colors: randColors(),
    route: [10286, 10282, 10278, 10277],
    phrases: ["C'est beau par ici !", "Je cherche la sortie d'Incarnam...", "Où est le guide touristique ?", "Tu peux me prendre en photo ?"]
  },
  {
    name: 'Riri', breed: 1, sex: 0, level: 20, colors: randColors(),
    route: [10312, 10311, 10306, 10307, 10308, 10309, 10314, 10313],
    phrases: ["Patrouille en cours, rien à signaler.", "Circulez, tout va bien.", "On garde un oeil sur le secteur.", "Reste groupé, Fifi !"]
  },
  {
    name: 'Fifi', breed: 11, sex: 1, level: 22, colors: randColors(),
    route: [10312, 10311, 10306, 10307, 10308, 10309, 10314, 10313],
    phrases: ["On a fait le tour du quartier ?", "J'ai soif, on s'arrête bientôt ?", "Signalez-moi tout comportement suspect.", "Riri, tu marches trop vite !"]
  },
  {
    name: 'CrocBlanc', breed: 8, sex: 0, level: 18, colors: randColors(),
    route: [10302, 10338, 10339, 10340, 10341, 10342, 10334, 10319, 10313, 10312],
    phrases: ["La piste du Bouftou Royal passe par ici.", "J'ai entendu un grognement dans le coin !", "On continue vers les champs de l'est.", "Moustache, tu suis ?"]
  },
  {
    name: 'Moustache', breed: 9, sex: 0, level: 20, colors: randColors(),
    route: [10302, 10338, 10339, 10340, 10341, 10342, 10334, 10319, 10313, 10312],
    phrases: ["Encore raté ce drop...", "Je couvre l'arrière-garde.", "Un bon chasseur ne se presse pas.", "CrocBlanc, attends-moi !"]
  },
  {
    name: 'Romeo', breed: 8, sex: 0, level: 15, colors: randColors(),
    route: [10286, 10290, 10288, 10287],
    phrases: ["Juliette, le paysage est magnifique ici !", "Rien n'est trop beau pour toi, Juliette.", "Promenons-nous encore un peu.", "Tu as vu ces fleurs ?"]
  },
  {
    name: 'Juliette', breed: 7, sex: 1, level: 14, colors: randColors(),
    route: [10286, 10290, 10288, 10287],
    phrases: ["Oh, Romeo, c'est adorable !", "On continue jusqu'au village ?", "Ne me lâche pas la main !", "C'est si romantique, Incarnam."]
  },
  {
    name: 'Camelot', breed: 3, sex: 0, level: 24, colors: randColors(),
    route: [10286, 10282, 10286, 10290, 10288, 10287],
    phrases: ["Marchandises de qualité ! Approchez !", "Je passe de village en village !", "Tout doit partir aujourd'hui !", "J'achète, je vends, je troque !"]
  },
  {
    name: 'Kevin59', breed: 8, sex: 0, level: 5, colors: randColors(),
    route: [10286, 10282, 10278, 10280, 10281, 10293, 10281, 10280, 10278, 10277],
    phrases: ["Heu... c'est où le village ?", "J'suis perdu moi...", "C'est quoi ce truc qui vole ?", "Comment on retourne à la case départ ?"]
  }
];

for (const t of TRAVELERS) {
  if (usedNames.has(t.name)) throw new Error('Nom voyageur en double : ' + t.name);
  const hops = t.teleportBack ? t.route.length - 1 : t.route.length;
  for (let i = 0; i < hops; i++) {
    const from = t.route[i], to = t.route[(i + 1) % t.route.length];
    if (!hasEdge(from, to)) throw new Error(`Route invalide pour ${t.name} : ${from} -> ${to}`);
  }
  addBot(Object.assign({ traveler: true, pools: [] }, t));
}

// ---------------------------------------------------------------------------
// 7. Conversations (histoires)
// ---------------------------------------------------------------------------
const conversations = [];
const incarnamConversations = [];
let convCounter = 0;

function conv(mapId, id, cast, cooldownSeconds, linePairs) {
  const c = { id: id || ('conv' + (++convCounter)), mapId, cast, cooldownSeconds, lines: [] };
  let t = 0;
  for (const [from, text] of linePairs) {
    c.lines.push({ from, text, delayMs: t === 0 ? 0 : 2400 });
    t++;
  }
  // verifications
  for (const name of cast) {
    const b = byName.get(name);
    if (!b) throw new Error(`Cast inconnu (${c.id}) : ${name}`);
    if (b.traveler) throw new Error(`Voyageur dans une conversation locale (${c.id}) : ${name}`);
    if (b.mapId !== mapId) throw new Error(`Mauvaise carte pour ${name} dans ${c.id} (${b.mapId} != ${mapId})`);
  }
  conversations.push(c);
  return c;
}
function iconv(id, cast, cooldownSeconds, linePairs) {
  const c = { id, cast, cooldownSeconds, lines: [] };
  let t = 0;
  for (const [from, text] of linePairs) {
    c.lines.push({ from, text, delayMs: t === 0 ? 0 : 2600 });
    t++;
  }
  for (const name of cast) if (!byName.has(name)) throw new Error(`Cast inconnu (${id}) : ${name}`);
  incarnamConversations.push(c);
  return c;
}

conv(10286, 'exploits-de-toto', ['Toto', 'Picsou', 'Chouquette'], 150, [
  ['Toto', "Les amis ! Figurez-vous que j'ai mis une raclée au Bouftou Royal hier soir !"],
  ['Picsou', "C'est ça, et moi j'ai trouvé un Dofus dans une vieille chaussette."],
  ['Chouquette', "Toto, tu dis ça à chaque fois que tu rates un donjon..."],
  ['Toto', "Mais non ! J'étais niveau 10 et lui niveau 30, c'était un combat épique !"],
  ['Picsou', "Niveau 10 ? Même mon portefeuille est plus haut niveau que toi."],
  ['Chouquette', "Arrête Picsou, il a peut-être rêvé très fort."],
  ['Toto', "Le prochain coup je vous ramène sa tête, vous allez voir !"]
]);

conv(10286, 'tarte-de-mamie', ['MamieGratin', 'Bilbo', 'Toto'], 160, [
  ['MamieGratin', "Qui veut goûter ma nouvelle tarte aux queues de Bouftou ?"],
  ['Bilbo', "Moi ! J'en ai entendu parler jusqu'à Astrub !"],
  ['Toto', "Attends... Il y a vraiment des queues de Bouftou là-dedans ?"],
  ['MamieGratin', "Bien sûr ! C'est ma grand-mère qui m'a donné la recette."],
  ['Bilbo', "Mmh, c'est... croustillant. Et ça a un petit goût de victoire."],
  ['Toto', "Bon, passe-moi une part, mais je veux pas savoir ce qu'il y a dedans."]
]);

conv(10286, 'business-de-picsou', ['Picsou', 'Chouquette'], 140, [
  ['Picsou', "Potions de soin maison ! Prix d'ami : 1 000 kamas."],
  ['Chouquette', "1 000 kamas ?! Mais elles coûtent 50 kamas chez le marchand !"],
  ['Picsou', "Oui, mais les miennes sont bénies par mes soins."],
  ['Chouquette', "Elles sont dans des flacons sales, Picsou."],
  ['Picsou', "Le cachet du professionnel, ma p'tite dame. Ça n'a pas de prix."],
  ['Chouquette', "À ce prix-là, je vais me soigner avec des Tofus."]
]);

conv(10282, 'rivalite-au-village', ['Kirikou', 'Naruto59', 'Fripouille'], 150, [
  ['Kirikou', "De toute façon, les Srams sont les meilleurs. Point final."],
  ['Naruto59', "Tu rigoles ? Un Iop bien stuffé, ça nettoie un donjon en deux coups d'épée !"],
  ['Fripouille', "Et un Ecaflip, ça se marre pendant que vous vous battez."],
  ['Kirikou', "Tu te caches derrière les autres, c'est tout."],
  ['Naruto59', "Répète un peu pour voir, la taupe !"],
  ['Fripouille', "Chers amis, je vous propose un pari : 100 kamas sur le prochain combat."],
  ['Kirikou', "Tenu ! Rendez-vous aux champs de bouftous."],
  ['Naruto59', "J'y serai. Et cette fois, pas de coup en traître !"]
]);

conv(10282, 'pari-de-fripouille', ['Fripouille', 'Kirikou'], 170, [
  ['Fripouille', "Tu sais que j'ai un flair légendaire pour les drops ?"],
  ['Kirikou', "Ton flair, c'est surtout que tu fouilles les cadavres avant tout le monde."],
  ['Fripouille', "Détail technique. Demain, je drop la queue de Bouftou dorée."],
  ['Kirikou', "Dans tes rêves. Je te parie 500 kamas que non."],
  ['Fripouille', "Chiche ! Prépare ta bourse, je sens que la chance tourne."]
]);

conv(10277, 'poete-et-sombre', ['Xx_DarkTofu_xX', 'Loulou'], 160, [
  ['Xx_DarkTofu_xX', "Les ténèbres m'appellent. Personne ne peut comprendre ma douleur..."],
  ['Loulou', "Coucou ! Tu veux une fleur ? Je viens d'en cueillir tout un bouquet !"],
  ['Xx_DarkTofu_xX', "... Une fleur ? Hmm. Elle est... pas trop moche."],
  ['Loulou', "Elle est magnifique, oui ! Bleue comme le ciel d'Incarnam !"],
  ['Xx_DarkTofu_xX', "Je... je vais la garder. Pour mes sombres affaires, évidemment."],
  ['Loulou', "Bien sûr ! Les sombres affaires, ça se fait toujours avec des fleurs."]
]);

conv(10278, 'tofu-perdu', ['Cocotte', 'Mimi', 'Roro'], 150, [
  ['Cocotte', "Oh non ! Mon petit Tofu a disparu ! Il était là il y a deux minutes !"],
  ['Mimi', "Un Tofu perdu ? Ça se mange, c'est ça ?"],
  ['Cocotte', "On ne mange pas les Tofus ! Ce sont des créatures sensibles et intelligentes !"],
  ['Roro', "Euh... Il est peut-être parti vers les champs ? J'ai vu des plumes par là-bas."],
  ['Cocotte', "Merci Roro ! Toi au moins, tu m'aides !"],
  ['Mimi', "Attends ! S'il est perché sur un arbre, je peux le faire tomber avec une pierre !"]
]);

conv(10290, 'grosbedo-a-faim', ['GrosBedo', 'Poupette', 'Chips'], 150, [
  ['GrosBedo', "Poupette ! Dix brochettes de Bouftou, dix ! Et pas de légumes !"],
  ['Poupette', "Dix ?! Tu vas exploser, GrosBedo. Et tu as déjà mangé trois marmites !"],
  ['Chips', "Moi j'ai même pas fini ma première brochette que lui il a déjà fini son assiette."],
  ['GrosBedo', "Un Sacrieur qui mange pas, c'est un Sacrieur mort. C'est bien connu."],
  ['Poupette', "C'est surtout une légende urbaine que tu as inventée hier."],
  ['GrosBedo', "Peu importe ! La science, c'est la science. Apporte les brochettes !"]
]);

conv(10290, 'potion-de-gargamel', ['Gargamel', 'Poupette'], 180, [
  ['Gargamel', "Poupette, goûte cette potion. Je crois que j'ai réussi quelque chose de grand."],
  ['Poupette', "Gargamel, ça sent le Tofu brûlé et la vieille chaussette."],
  ['Gargamel', "Le secret d'une bonne potion, c'est le parfum qui prend aux narines."],
  ['Poupette', "Ou qui fait fuir les clients. Tu veux que je mette du thym dedans ?"],
  ['Gargamel', "Jamais ! Ma grand-mère n'aurait jamais mis du thym dans sa potion."]
]);

conv(10302, 'recrutement-donjon', ['Ninou', 'Zaza', 'Gandalf', 'Legolas'], 130, [
  ['Ninou', "Bon, on cherche un quatrième pour le donjon d'Incarnam. Un volontaire ?"],
  ['Zaza', "Moi je viens, mais je préviens : je fuis dès que le boss me regarde."],
  ['Gandalf', "Je peux soigner. Enfin, théoriquement. Je suis plus spécialisé dans les feux d'artifice."],
  ['Legolas', "Un Crâ qui tire de loin, ça vous va ? Je vise les yeux des monstres."],
  ['Ninou', "Va pour le Crâ. Et Gandalf... essaie de viser le boss, pas mes cheveux."],
  ['Gandalf', "Aucune garantie. Mes boules de feu ont un sens de l'humour très développé."],
  ['Zaza', "Super. On va tous mourir en rigolant."],
  ['Legolas', "C'est déjà mieux que de mourir en pleurant."]
]);

conv(10302, 'strategie-donjon', ['Ninou', 'Gandalf', 'Zaza'], 175, [
  ['Ninou', "Donc, moi je tanke, Gandalf soigne, et Zaza... qu'est-ce que tu fais déjà ?"],
  ['Zaza', "Je fais des ralentissements. Et parfois je fais semblant de lancer un sort."],
  ['Gandalf', "C'est déjà ça. Un jour il faudra que tu lances vraiment."],
  ['Zaza', "Ho, doucement, je suis niveau 15 moi, pas 200 !"],
  ['Ninou', "Bon, on y va. Et cette fois, personne ne fuit avant le deuxième monstre !"],
  ['Zaza', "Promis. Enfin... si le premier monstre est gentil."]
]);

conv(10312, 'chasse-au-bouftou-royal', ['BouftouKing', 'Lapinou'], 150, [
  ['BouftouKing', "Chut ! Tu entends ce grognement ? C'est lui. Le Bouftou Royal."],
  ['Lapinou', "Je vois qu'un gros Bouftou là-bas, il a l'air de brouter."],
  ['BouftouKing', "C'est exactement comme ça qu'il agit. Il fait semblant de brouter."],
  ['Lapinou', "Il broute quand même vachement fort pour un roi."],
  ['BouftouKing', "Un jour je l'attraperai. Et ensuite, je le mettrai sur ma tête."],
  ['Lapinou', "Sur ta tête ? Tu veux me tuer ou quoi ?"]
]);

conv(10342, 'drop-legendarire', ['Roudoudou', 'Chocolat', 'Poulette'], 150, [
  ['Roudoudou', "Ça y est, j'ai drop ma centième queue de Bouftou !"],
  ['Chocolat', "Centime ? Félicitations ! Tu vas pouvoir ouvrir une boutique !"],
  ['Roudoudou', "Et encore, j'ai pas compté les poils et les œufs de Tofu."],
  ['Poulette', "Moi je dis, celui qui a le plus de chance au drop, ça se voit sur sa tête."],
  ['Chocolat', "Et ça se voit surtout sur le nombre de bosses sur la tienne."],
  ['Poulette', "Oh, ça va, vous êtes tous jaloux !"]
]);

conv(10335, 'entree-du-donjon', ['Conan', 'Xena', 'Merlin'], 140, [
  ['Conan', "Bon, on entre et on tape tout ce qui bouge !"],
  ['Merlin', "Attends, Conan. On n'a pas de soigneur, pas de plan, et tu as oublié tes potions."],
  ['Xena', "Moi je peux tanker. Mais il me faut quelqu'un pour soigner."],
  ['Conan', "Tu exagères toujours. Le donjon d'Incarnam, c'est de la rigolade."],
  ['Merlin', "La dernière fois que tu as dit ça, on a fini à poil devant le boss."],
  ['Xena', "Et c'est moi qui ai dû vous traîner jusqu'au zaap."],
  ['Conan', "Bon, d'accord. On recrute d'abord, et après on tape tout ce qui bouge."]
]);

// Conversations canal Incarnam (entre bots sur des cartes differentes)
iconv('debat-des-elements', ['Toto', 'Kirikou', 'Picsou', 'Zaza'], 200, [
  ['Toto', "Question sérieuse : c'est quoi le meilleur élément d'Incarnam ?"],
  ['Kirikou', "Terre. Sans hésiter. Les Bouftous n'aiment pas ça."],
  ['Picsou', "Feu. Tout brûle. Et en plus, ça fait de la lumière pour compter les kamas."],
  ['Zaza', "Air. On bouge plus vite pour fuir les combats."],
  ['Toto', "Et l'eau ? Personne a dit l'eau ?"],
  ['Picsou', "L'eau, c'est bon pour les poissons et les mauvais joueurs."]
]);

iconv('ou-est-astrub', ['Cracotte', 'Gandalf', 'Bilbo'], 220, [
  ['Cracotte', "Bonjour ! Quelqu'un peut me dire où est Astrub ?"],
  ['Gandalf', "Suis la route au sud d'Incarnam, puis laisse le grand portail te guider."],
  ['Bilbo', "Moi j'ai suivi un Tofu pendant trois heures, il m'a mené nulle part."],
  ['Gandalf', "C'est un Tofu, Bilbo. Il ne connaît pas la route."],
  ['Cracotte', "Donc je dois pas suivre les Tofus. C'est noté !"]
]);

iconv('concours-de-peche', ['Chips', 'Cocotte', 'Bilbo'], 230, [
  ['Chips', "Ce week-end, grand concours de pêche au lac d'Incarnam !"],
  ['Cocotte', "J'y serai ! J'ai dressé mon Tofu pour qu'il plonge chercher les poissons."],
  ['Bilbo', "C'est de la triche, ça ! Mon Bouftou, lui, il regarde juste l'eau."],
  ['Chips', "On accepte les Bouftous spectateurs. Inscription gratuite !"],
  ['Cocotte', "Et le gagnant gagne quoi ? Trois poissons et un Tofu ?"],
  ['Chips', "Le gagnant gagne le droit de payer la tournée au village !"]
]);

iconv('bouftou-royal', ['BouftouKing', 'Naruto59', 'Conan'], 210, [
  ['BouftouKing', "J'ai localisé le Bouftou Royal ! Il est dans les champs de l'est !"],
  ['Naruto59', "Génial ! On y va, et cette fois on le mange !"],
  ['BouftouKing', "On ne mange pas le Bouftou Royal ! On le capture !"],
  ['Conan', "On peut le manger après l'avoir capturé ?"],
  ['BouftouKing', "Vous êtes désespérants. Aucun respect pour la légende."]
]);

iconv('legende-du-dofus-tofu', ['Xx_DarkTofu_xX', 'Loulou', 'Fripouille'], 240, [
  ['Xx_DarkTofu_xX', "On dit qu'un Tofu doré apparaît certains soirs dans les champs..."],
  ['Loulou', "C'est vrai ! Mon voisin a dit que son cousin l'avait vu !"],
  ['Fripouille', "Ton voisin, c'est le mec qui a vu un dragon dans son poulailler, non ?"],
  ['Xx_DarkTofu_xX', "Peu importe. Les ténèbres et le doré ne font pas bon ménage."],
  ['Loulou', "Moi j'y crois ! Et je l'appellerai Tofu-Chéri !"]
]);

iconv('alerte-donjon', ['Ninou', 'Xena', 'Merlin', 'Conan'], 200, [
  ['Ninou', "Alerte ! Il manque un tank pour le donjon d'Incarnam !"],
  ['Xena', "Un tank ? J'arrive ! J'adore encaisser les coups !"],
  ['Merlin', "Je soigne ! Enfin, je soigne tout ce qui est à moins de trois mètres de moi."],
  ['Conan', "Et moi je suis le chef. C'est moi qui crie « en avant »."],
  ['Ninou', "Bon, vous êtes embauchés. Rendez-vous à l'entrée du donjon !"]
]);

iconv('impots-incarnam', ['Picsou', 'MamieGratin', 'Gargamel'], 240, [
  ['Picsou', "Dites-donc, il paraît que le roi d'Incarnam veut lever un impôt sur les drops !"],
  ['MamieGratin', "Un impôt sur les queues de Bouftou ? Mais où va le monde !"],
  ['Gargamel', "Moi je dis, il faut vendre avant qu'il ne l'apprenne !"],
  ['Picsou', "Excellente idée. Je rachète tout à moitié prix, c'est pour votre bien."],
  ['MamieGratin', "Picsou, tu es le seul à t'enrichir dans cette histoire !"]
]);

iconv('question-de-noob', ['Doudou', 'Picsou', 'FeeClochette'], 220, [
  ['Doudou', "Salut ! Pourquoi mon personnage il a même pas d'arme ?"],
  ['FeeClochette', "Va voir le marchand du village, il vend des armes à 20 kamas !"],
  ['Picsou', "Chez moi c'est 50 kamas, mais elles sont bénies."],
  ['Doudou', "C'est quoi la différence entre 20 et 50 kamas ?"],
  ['Picsou', "30 kamas."],
  ['FeeClochette', "Ne l'écoute pas Doudou, viens, je t'emmène au marché."]
]);

iconv('match-toto-naruto', ['Toto', 'Naruto59', 'Fripouille', 'Chouquette'], 230, [
  ['Fripouille', "Mesdames et messieurs, ce soir : Toto l'intrépide affronte Naruto59 le teigneux !"],
  ['Toto', "J'ai déjà gagné, je n'ai même pas besoin de me battre."],
  ['Naruto59', "Pareil. Sauf que moi, je le pense vraiment."],
  ['Chouquette', "Les garçons, vous êtes tous les deux nuls, on le sait depuis le début."],
  ['Fripouille', "Et la grande gagnante est... Chouquette, par K.-O. technique !"]
]);

// ---------------------------------------------------------------------------
// 7bis. Bots pecheurs du lac d'Incarnam (cartes 10332, 10319, 10333, 10334)
// Ils restent au bord de l'eau, face a une zone de peche (objet 7529), et
// lancent l'animation de peche (GA501) sans jamais parler.
// cell = case marchable adjacente, fishingCell = case de peche visee.
// ---------------------------------------------------------------------------
const LAKE_FISHERS = [
  // 10332 (4,4)
  { name: 'Carpe',     mapId: 10332, cell: 222, fishingCell: 223, breed: 7,  sex: 1, level: 18, colors: ['4169e1', '20b2aa', '7fffd4'] },
  { name: 'Brochet',   mapId: 10332, cell: 301, fishingCell: 300, breed: 8,  sex: 0, level: 24, colors: ['2e8b57', '3cb371', '8fbc8f'] },
  { name: 'Barbeau',   mapId: 10332, cell: 323, fishingCell: 324, breed: 3,  sex: 0, level: 16, colors: ['8b4513', 'cd853f', 'f4a460'] },
  { name: 'Goujon',    mapId: 10332, cell: 455, fishingCell: 456, breed: 11, sex: 0, level: 21, colors: ['4682b4', '708090', 'b0c4de'] },
  // 10319 (5,4)
  { name: 'Truite',    mapId: 10319, cell: 179, fishingCell: 208, breed: 10, sex: 1, level: 15, colors: ['ff69b4', 'ffa07a', 'ffd700'] },
  { name: 'Anguille',  mapId: 10319, cell: 254, fishingCell: 253, breed: 4,  sex: 0, level: 27, colors: ['556b2f', '6b8e23', 'daa520'] },
  { name: 'Gardon',    mapId: 10319, cell: 386, fishingCell: 385, breed: 12, sex: 0, level: 19, colors: ['dc143c', 'ff6347', 'ff8c00'] },
  // 10333 (4,5)
  { name: 'Sardine',   mapId: 10333, cell: 63,  fishingCell: 64,  breed: 5,  sex: 1, level: 14, colors: ['1e90ff', '40e0d0', '7fffd4'] },
  { name: 'Maquereau', mapId: 10333, cell: 192, fishingCell: 193, breed: 9,  sex: 0, level: 22, colors: ['9370db', 'dda0dd', 'c71585'] },
  { name: 'Tanche',    mapId: 10333, cell: 296, fishingCell: 297, breed: 6,  sex: 1, level: 17, colors: ['daa520', 'f5c542', 'b8860b'] },
  // 10334 (5,5)
  { name: 'Perche',    mapId: 10334, cell: 38,  fishingCell: 37,  breed: 2,  sex: 1, level: 20, colors: ['20b2aa', '3cb371', '7fffd4'] },
  { name: 'Carpette',  mapId: 10334, cell: 141, fishingCell: 140, breed: 7,  sex: 1, level: 12, colors: ['ff8c00', 'f4a460', 'ffd700'] },
  { name: 'Saumon',    mapId: 10334, cell: 380, fishingCell: 351, breed: 1,  sex: 0, level: 25, colors: ['d94f70', 'ff69b4', 'ffa07a'] }
];
for (const f of LAKE_FISHERS) {
  if (usedNames.has(f.name)) throw new Error('Nom de pecheur en double : ' + f.name);
  usedNames.add(f.name);
  // Ajout direct (sans addBot) pour ne pas consommer le RNG deterministe
  // et garder les autres bots generes a l'identique.
  const b = Object.assign({
    pools: [],
    phrases: [],
    greetings: [],
    fisher: true,
    silent: true
  }, f);
  BOTS.push(b);
  byName.set(b.name, b);
}

// ---------------------------------------------------------------------------
// 7ter. Bots bucherons : foret d'Astrub (7387, 7388, 7372) et foret
// d'Incarnam (0,4 0,5 1,5 1,4 2,4 2,5 2,6 1,6 -> 10345 10346 10347 10344
// 10343 10348 10349 10351). Le serveur leur fait couper tous les frenes
// accessibles de leur carte (plus de quota 1/3).
// Ajout direct pour ne pas consommer le RNG deterministe des autres bots.
// ---------------------------------------------------------------------------
const LUMBERJACK_BOTS = [
  { name: 'BrouceBoulgoure', mapId: 7387, breed: 8,  sex: 0, level: 20, colors: ['2e8b57', '8b4513', 'daa520'] },
  { name: 'Copeau',          mapId: 7388, breed: 3,  sex: 1, level: 17, colors: ['cd853f', '8b4513', 'f4a460'] },
  { name: 'TroncSec',        mapId: 7372, breed: 10, sex: 0, level: 23, colors: ['556b2f', '6b8e23', 'b8860b'] },
  // Incarnam (foret au sud-ouest) : un bucheron par carte demandee
  { name: 'FendeurDeFrene', mapId: 10345, breed: 8,  sex: 0, level: 18, colors: ['2e8b57', '8b4513', 'daa520'] },
  { name: 'CogneDur',       mapId: 10346, breed: 3,  sex: 0, level: 21, colors: ['556b2f', '6b8e23', 'b8860b'] },
  { name: 'Rondin',         mapId: 10347, breed: 10, sex: 1, level: 16, colors: ['8b4513', 'cd853f', 'f4a460'] },
  { name: 'Fagotin',        mapId: 10344, breed: 12, sex: 0, level: 19, colors: ['3cb371', '8fbc8f', '6b8e23'] },
  { name: 'BoisSec',        mapId: 10343, breed: 4,  sex: 0, level: 22, colors: ['6b8e23', '556b2f', 'daa520'] },
  { name: 'CoupeBois',      mapId: 10348, breed: 9,  sex: 0, level: 20, colors: ['8b4513', 'a0522d', 'd2b48c'] },
  { name: 'BrancheMorte',   mapId: 10349, breed: 11, sex: 1, level: 17, colors: ['2e8b57', '556b2f', 'f5deb3'] },
  { name: 'TroncDroit',     mapId: 10351, breed: 5,  sex: 0, level: 23, colors: ['4682b4', '6b8e23', '8b4513'] }
];
for (const l of LUMBERJACK_BOTS) {
  if (usedNames.has(l.name)) throw new Error('Nom de bucheron en double : ' + l.name);
  usedNames.add(l.name);
  const b = Object.assign({
    pools: ['lumberjack'],
    phrases: [],
    greetings: [],
    lumberjack: true
  }, l);
  BOTS.push(b);
  byName.set(b.name, b);
}

// ---------------------------------------------------------------------------
// 7quater. Bots paysans dans les champs de ble d'Incarnam.
// Le serveur ne leur fait recolter que du ble (objet interactif 38 / skill 45),
// sans quota 1/3 : tout le ble mur de la carte est recoltable.
// Ajout direct pour ne pas consommer le RNG deterministe des autres bots.
// ---------------------------------------------------------------------------
const FARMER_BOTS = [
  { name: 'JeanBle',      mapId: 10303, breed: 8,  sex: 0, level: 16, colors: ['d4a017', 'f0c040', '8b4513'] },
  { name: 'Moissonneur',  mapId: 10306, breed: 3,  sex: 0, level: 20, colors: ['daa520', 'b8860b', '6b8e23'] },
  { name: 'Faucheur',     mapId: 10306, breed: 1,  sex: 1, level: 18, colors: ['556b2f', '8fbc8f', 'f5c542'] },
  { name: 'Gerbe',        mapId: 10307, breed: 11, sex: 0, level: 14, colors: ['f4a460', 'cd853f', 'ffd700'] },
  { name: 'Epi',          mapId: 10308, breed: 2,  sex: 1, level: 12, colors: ['f5c542', 'e8b06a', '3cb371'] },
  { name: 'Chaume',       mapId: 10309, breed: 10, sex: 0, level: 19, colors: ['b8860b', 'daa520', '8b4513'] },
  { name: 'Rateau',       mapId: 10310, breed: 12, sex: 0, level: 22, colors: ['6b8e23', '9acd32', 'f0e68c'] },
  { name: 'Sillon',       mapId: 10310, breed: 5,  sex: 1, level: 17, colors: ['8b4513', 'a0522d', 'f5deb3'] },
  { name: 'Jachere',      mapId: 10311, breed: 9,  sex: 1, level: 21, colors: ['2e8b57', '3cb371', 'd4a017'] },
  { name: 'Laboureur',    mapId: 10311, breed: 4,  sex: 0, level: 24, colors: ['cd853f', 'deb887', '8fbc8f'] },
  { name: 'BleDOr',       mapId: 10313, breed: 7,  sex: 0, level: 15, colors: ['ffd700', 'f5c542', '6b8e23'] }
];
for (const f of FARMER_BOTS) {
  if (usedNames.has(f.name)) throw new Error('Nom de paysan en double : ' + f.name);
  usedNames.add(f.name);
  const b = Object.assign({
    pools: [],
    phrases: [],
    greetings: [],
    farmer: true,
    silent: true
  }, f);
  BOTS.push(b);
  byName.set(b.name, b);
}

// ---------------------------------------------------------------------------
// 7quinter. Bots marchands (mode marchand) aux points strategiques d'Incarnam.
// Ils vendent des objets au jet parfait (ou des consommables a prix fixe) via
// une boutique de joueur (paquets GM marchand + EL). Ajout direct pour ne pas
// consommer le RNG deterministe des autres bots.
// ---------------------------------------------------------------------------
const MERCHANT_BOTS = [
  {
    // Village principal : epicerie / potions de base
    name: 'Gaspard', mapId: 10286, breed: 3, sex: 0, level: 25,
    colors: ['e8b06a', 'f5c542', '8b4513'],
    merchantItems: [
      { templateId: 1182, quantity: 10, price: 50 },
      { templateId: 1183, quantity: 10, price: 100 },
      { templateId: 283, quantity: 5, price: 150 },
      { templateId: 548, quantity: 5, price: 100 },
      { templateId: 10792, quantity: 10, price: 30 },
      { templateId: 10793, quantity: 20, price: 20 },
      { templateId: 468, quantity: 20, price: 25 },
      { templateId: 8543, quantity: 10, price: 40 }
    ]
  },
  {
    // Devant la taverne (10302, juste a l'exterieur du batiment 10354) : armurerie
    name: 'Lucien', mapId: 10302, cell: 341, breed: 8, sex: 0, level: 28,
    colors: ['c0632a', 'a4452f', 'd94f70'],
    merchantItems: [
      { templateId: 40, quantity: 1 },
      { templateId: 42, quantity: 1 },
      { templateId: 43, quantity: 1 },
      { templateId: 44, quantity: 1 },
      { templateId: 88, quantity: 1 },
      { templateId: 90, quantity: 1 },
      { templateId: 94, quantity: 1 },
      { templateId: 96, quantity: 1 },
      { templateId: 132, quantity: 1 },
      { templateId: 138, quantity: 1 },
      { templateId: 144, quantity: 1 },
      { templateId: 150, quantity: 1 }
    ]
  },
  {
    // Devant le batiment voisin (10302, juste a l'exterieur du batiment 10355) : equipements de depart
    name: 'Mireille', mapId: 10302, cell: 346, breed: 10, sex: 1, level: 26,
    colors: ['3d7a52', '8fbc8f', 'f5c542'],
    merchantItems: [
      { templateId: 2478, quantity: 1 },
      { templateId: 764, quantity: 1 },
      { templateId: 2425, quantity: 1 },
      { templateId: 2475, quantity: 1 },
      { templateId: 785, quantity: 1 },
      { templateId: 2477, quantity: 1 },
      { templateId: 297, quantity: 1 },
      { templateId: 890, quantity: 1 },
      { templateId: 2422, quantity: 1 },
      { templateId: 935, quantity: 1 }
    ]
  },
  {
    // Lac d'Incarnam : poissonnerie / peche
    name: 'Marius', mapId: 10332, breed: 12, sex: 0, level: 24,
    colors: ['1e90ff', '40e0d0', '7fffd4'],
    merchantItems: [
      { templateId: 596, quantity: 1, price: 250 },
      { templateId: 2188, quantity: 1, price: 100 },
      { templateId: 1782, quantity: 20, price: 30 },
      { templateId: 1844, quantity: 20, price: 40 },
      { templateId: 1847, quantity: 20, price: 80 },
      { templateId: 603, quantity: 10, price: 70 },
      { templateId: 607, quantity: 10, price: 70 },
      { templateId: 1762, quantity: 10, price: 60 }
    ]
  },
  {
    // Champs de ble : produits de la ferme / boulangerie
    name: 'Jeanne', mapId: 10307, breed: 7, sex: 1, level: 23,
    colors: ['daa520', 'b8860b', '6b8e23'],
    merchantItems: [
      { templateId: 289, quantity: 50, price: 15 },
      { templateId: 285, quantity: 30, price: 50 },
      { templateId: 286, quantity: 20, price: 30 },
      { templateId: 284, quantity: 30, price: 20 },
      { templateId: 536, quantity: 10, price: 100 },
      { templateId: 1738, quantity: 10, price: 100 },
      { templateId: 468, quantity: 20, price: 30 }
    ]
  },
  {
    // Entree du donjon d'Incarnam : ravitaillement d'aventure
    name: 'Barnabe', mapId: 10335, breed: 11, sex: 0, level: 30,
    colors: ['8f2f3f', 'd94f70', 'ffd700'],
    merchantItems: [
      { templateId: 1182, quantity: 15, price: 50 },
      { templateId: 1183, quantity: 15, price: 100 },
      { templateId: 283, quantity: 10, price: 150 },
      { templateId: 282, quantity: 5, price: 400 },
      { templateId: 548, quantity: 10, price: 100 },
      { templateId: 10792, quantity: 10, price: 30 },
      { templateId: 468, quantity: 20, price: 25 }
    ]
  },
  {
    // Depart des classes / debut du convoi vers Astrub : ressources et drops
    name: 'Aldric', mapId: 10273, breed: 4, sex: 0, level: 27,
    colors: ['708090', 'b22222', 'daa520'],
    merchantItems: [
      { templateId: 301, quantity: 30 },
      { templateId: 375, quantity: 10 },
      { templateId: 366, quantity: 20 },
      { templateId: 383, quantity: 20 },
      { templateId: 384, quantity: 20 },
      { templateId: 304, quantity: 20 },
      { templateId: 388, quantity: 20 },
      { templateId: 362, quantity: 20 },
      { templateId: 363, quantity: 20 },
      { templateId: 364, quantity: 20 },
      { templateId: 407, quantity: 10 }
    ]
  },
  // --- Marchands de Dofus : Astrub (zaap 7411) et Bonta (zaap 4263) ---
  // Un seul Dofus par marchand, au prix HDV, avec annonce dans le canal commerce.
  {
    name: 'Amaury', mapId: 7411, breed: 5, sex: 0, level: 60,
    colors: ['ff8c00', 'f5c542', 'ffffff'],
    merchantCity: 'Astrub',
    merchantMessage: 'vend %item% %price% à %city% en %pos%',
    merchantItems: [{ templateId: 972, quantity: 1 }]
  },
  {
    name: 'Benoit', mapId: 7411, breed: 9, sex: 1, level: 60,
    colors: ['2e8b57', '90ee90', 'f5f5f5'],
    merchantCity: 'Astrub',
    merchantMessage: 'vend %item% %price% à %city% en %pos%',
    merchantItems: [{ templateId: 737, quantity: 1 }]
  },
  {
    name: 'Cyril', mapId: 7411, breed: 6, sex: 0, level: 60,
    colors: ['6b8e23', '9acd32', 'd2b48c'],
    merchantCity: 'Astrub',
    merchantMessage: 'vend %item% %price% à %city% en %pos%',
    merchantItems: [{ templateId: 8072, quantity: 1 }]
  },
  {
    name: 'Gauthier', mapId: 4263, breed: 8, sex: 0, level: 80,
    colors: ['daa520', 'ffd700', '8b4513'],
    merchantCity: 'Bonta',
    merchantMessage: 'vend %item% %price% à %city% en %pos%',
    merchantItems: [{ templateId: 7754, quantity: 1 }]
  },
  {
    name: 'Hugo', mapId: 4263, breed: 7, sex: 1, level: 80,
    colors: ['800080', '9370db', 'ffd700'],
    merchantCity: 'Bonta',
    merchantMessage: 'vend %item% %price% à %city% en %pos%',
    merchantItems: [{ templateId: 694, quantity: 1 }]
  },
  {
    name: 'Isidore', mapId: 4263, breed: 3, sex: 0, level: 80,
    colors: ['008080', '40e0d0', 'ffffff'],
    merchantCity: 'Bonta',
    merchantMessage: 'vend %item% %price% à %city% en %pos%',
    merchantItems: [{ templateId: 739, quantity: 1 }]
  },
  {
    name: 'Joachim', mapId: 4263, breed: 10, sex: 1, level: 80,
    colors: ['ffffff', 'c0c0c0', 'ffd700'],
    merchantCity: 'Bonta',
    merchantMessage: 'vend %item% %price% à %city% en %pos%',
    merchantItems: [{ templateId: 6980, quantity: 1 }]
  },
  {
    // Foire du Trool [-9, -41] (entree du Gladiatrool) : jetons d'entree a 1 kama symbolique
    name: 'Brutus', mapId: 3451, breed: 8, sex: 0, level: 70,
    colors: ['8b4513', 'b22222', 'daa520'],
    merchantItems: [{ templateId: 12804, quantity: 100, price: 1 }]
  }
];
for (const m of MERCHANT_BOTS) {
  if (usedNames.has(m.name)) throw new Error('Nom de marchand en double : ' + m.name);
  usedNames.add(m.name);
  const b = Object.assign({
    pools: [],
    phrases: [],
    greetings: [],
    merchant: true,
    silent: true
  }, m);
  BOTS.push(b);
  byName.set(b.name, b);
}

// ---------------------------------------------------------------------------
// 7sexies. Bots combattants : un bot sur chaque carte d'Incarnam avec des
// monstres. Il lance un combat fictif (non rejoignable) contre un groupe de
// monstres existant, puis le groupe est retire et son reapparition est
// programmee (spawnAfterTimeGroup), ce qui fait pop de nouveaux monstres.
// Ajout direct pour ne pas consommer le RNG deterministe des autres bots.
// ---------------------------------------------------------------------------
function collectIncarnamMonsterMaps() {
  const byId = new Map();
  const stack = [mapsScriptsRoot];
  while (stack.length) {
    const dir = stack.pop();
    for (const ent of fs.readdirSync(dir, { withFileTypes: true })) {
      const full = path.join(dir, ent.name);
      if (ent.isDirectory()) {
        stack.push(full);
      } else if (ent.name.endsWith('.lua')) {
        const m = ent.name.match(/^(\d+)_/);
        if (!m) continue;
        const id = +m[1];
        if (id < 10258 || id > 10360 || byId.has(id)) continue;
        const txt = fs.readFileSync(full, 'utf8');
        if (!/MapDef\s*\(/.test(txt)) continue;
        const allowed = txt.match(/map\.allowedMobGrades\s*=\s*\{([\s\S]*?)\n\}/);
        if (!allowed || !/\{\s*\d+\s*,\s*\d+\s*\}/.test(allowed[1])) continue;
        const mc = txt.match(/map\.mobGroupsCount\s*=\s*(\d+)/);
        if (!mc || +mc[1] <= 0) continue;
        byId.set(id, true);
      }
    }
  }
  return [...byId.keys()].sort((a, b) => a - b);
}

const MOB_FIGHTER_MAPS = collectIncarnamMonsterMaps();
// Vrais pseudos de joueurs pour les combattants d'Incarnam (un par carte).
const MOB_FIGHTER_NAMES = [
  'Aubin', 'Aymeric', 'Clotaire', 'Dagobert', 'Enguerrand', 'Firmin',
  'Gauvain', 'Hardouin', 'Isabeau', 'Jaufre', 'Kael', 'Landry',
  'Mathurin', 'Nolwenn', 'Oriane', 'Perceval', 'Tristan', 'Renaud',
  'Gildas', 'Gautier', 'Ulysse', 'Léandre', 'Wandrille', 'Yann',
  'Anselme', 'Alaric', 'Brice', 'Corentin', 'Doria', 'Eudes',
  'Flavien', 'Grégoire', 'Hélène', 'Loup', 'Jocelyn', 'Katell',
  'Loïc', 'Maël', 'Nolan'
];
const MOB_FIGHTER_BOTS = MOB_FIGHTER_MAPS.map((mapId, i) => ({
  name: MOB_FIGHTER_NAMES[i] || ('Chasseur' + mapId),
  mapId,
  breed: (i % 12) + 1,
  sex: i % 2,
  level: 20 + (i % 10),
  colors: [
    PALETTE[i % PALETTE.length],
    PALETTE[(i * 7 + 3) % PALETTE.length],
    PALETTE[(i * 13 + 5) % PALETTE.length]
  ]
}));
for (const f of MOB_FIGHTER_BOTS) {
  if (usedNames.has(f.name)) throw new Error('Nom de combattant en double : ' + f.name);
  usedNames.add(f.name);
  const b = Object.assign({
    pools: [],
    phrases: [],
    greetings: [],
    mobFighter: true,
    silent: true
  }, f);
  BOTS.push(b);
  byName.set(b.name, b);
}

// ---------------------------------------------------------------------------
// 7septies. Bots voyageurs de zaap : apparaissent devant le zaap, marchent
// vers une vraie sortie de la carte, changent de carte puis disparaissent
// avant de revenir plus tard. Les sorties utilisees sont celles des scripts
// de la carte (map.onMovementEnd / moveEndTeleport).
// ---------------------------------------------------------------------------
const ZAAP_BOTS = [];
for (const zaap of zaapMaps) {
  const exits = travelEdges[zaap.id] || [];
  if (!exits.length) continue;
  for (let i = 0; i < 2; i++) {
    const name = nextName();
    if (usedNames.has(name)) throw new Error('Nom de bot zaap en double : ' + name);
    usedNames.add(name);
    const b = {
      name,
      mapId: zaap.id,
      breed: randInt(1, 12),
      sex: randInt(0, 1),
      level: randInt(5, 40),
      colors: randColors(),
      traveler: true,
      zaapTraveler: true,
      dwellMinMs: 1500,
      dwellMaxMs: 4500,
      respawnMinMs: 12000,
      respawnMaxMs: 35000,
      pools: [],
      phrases: [],
      greetings: []
    };
    ZAAP_BOTS.push(b);
    BOTS.push(b);
    byName.set(b.name, b);
  }
}

// ---------------------------------------------------------------------------
// 8. Construction du JSON final
// ---------------------------------------------------------------------------
const globalGreetings = [
  "Salut #name !",
  "Bienvenue #name !",
  "Yo #name !",
  "Hey #name, ça va ?",
  "Bienvenue sur Incarnam #name !",
  "#name ! Tu viens farmer avec nous ?",
  "Tiens, du monde ! Salut #name !",
  "Ah, #name ! On t'attendait pour le donjon !"
];

const globalPhrases = [
  "Salut tout le monde !",
  "Quelqu'un sait où se trouve le donjon d'Incarnam ?",
  "Je cherche du monde pour farmer les bouftous !",
  "J'ai drop une queue de Bouftou, enfin !",
  "C'est où le zaap le plus proche ?",
  "Quelqu'un veut faire un groupe ?",
  "J'ai une de ces chances au drop aujourd'hui !",
  "Vivement le niveau 20 pour aller à Astrub !",
  "Ce serveur est trop bien, il y a du monde partout !",
  "Qui veut m'accompagner pour les Tofus ?"
];

const incarnamMessages = [
  "Salut les noobs d'Incarnam !",
  "Quelqu'un veut faire le donjon d'Incarnam ? Il manque 2 personnes",
  "Où est-ce qu'on trouve des Tofus sur Incarnam ?",
  "J'ai drop un Dofus Tofu, si si je vous jure",
  "Comment on tue le Bouftou Royal ?",
  "Ça fait plaisir de voir du monde sur Incarnam !",
  "Qui peut m'aider pour la quête du zaap ?",
  "Vous savez où sont les minerais sur Incarnam ?",
  "Venez au village, il y a du monde !",
  "Bonne chance à tous pour vos drops !",
  "Quelqu'un vend une arme pas trop chère ?",
  "Le serveur est vivant ce soir, j'adore !"
];

// Reset : on ne garde que les bots fonctionnels (voyageurs, convoi Astrub,
// recolteurs peche/paysan/bucheron et marchands). Les bots ambiants qui
// discutaient et leurs conversations/phrases/salutations sont supprimes.
const FUNCTIONAL_ONLY = true;
const KEPT_BOTS = FUNCTIONAL_ONLY
  ? BOTS.filter(b => b.traveler || b.fisher || b.farmer || b.lumberjack || b.merchant || b.mobFighter)
  : BOTS;

const outBots = KEPT_BOTS.map(b => {
  const o = {
    name: b.name,
    breed: b.breed,
    sex: b.sex,
    level: b.level,
    colors: b.colors
  };
  if (b.traveler) {
    o.traveler = true;
    if (b.zaapTraveler) {
      o.zaapTraveler = true;
      o.mapId = b.mapId;
      o.dwellMinMs = b.dwellMinMs;
      o.dwellMaxMs = b.dwellMaxMs;
      o.respawnMinMs = b.respawnMinMs;
      o.respawnMaxMs = b.respawnMaxMs;
    } else {
      o.route = b.route;
      if (b.teleportBack) {
        o.teleportBack = true;
        o.cell = b.cell;
        o.returnCell = b.returnCell;
        o.dwellMinMs = b.dwellMinMs;
        o.dwellMaxMs = b.dwellMaxMs;
        o.startIndex = b.startIndex || 0;
      }
    }
  } else {
    o.mapId = b.mapId;
    if (b.fisher) {
      o.fisher = true;
      o.silent = true;
      o.cell = b.cell;
      o.fishingCell = b.fishingCell;
    }
    if (b.lumberjack) {
      o.lumberjack = true;
      o.silent = true;
      if (b.cell) o.cell = b.cell;
    }
    if (b.farmer) {
      o.farmer = true;
      o.silent = true;
      if (b.cell) o.cell = b.cell;
    }
    if (b.merchant) {
      o.merchant = true;
      o.silent = true;
      if (b.cell) o.cell = b.cell;
      o.merchantItems = b.merchantItems;
      if (b.merchantMessage) o.merchantMessage = b.merchantMessage;
      if (b.merchantCity) o.merchantCity = b.merchantCity;
      if (b.merchantMessageIntervalSeconds) o.merchantMessageIntervalSeconds = b.merchantMessageIntervalSeconds;
    }
    if (b.mobFighter) {
      o.mobFighter = true;
      o.silent = true;
      if (b.cell) o.cell = b.cell;
    }
  }
  // Bots fonctionnels silencieux : pas de phrases/greetings scriptes.
  o.phrases = [];
  return o;
});

const outTravelEdges = travelEdges;

const finalJson = {
  greetingCooldownMinutes: 10,
  greetings: [],
  phrases: [],
  incarnamMessages: [],
  speakers: [],
  bots: outBots,
  conversations: [],
  incarnamConversations: [],
  travelEdges: outTravelEdges,
  updatedAt: Date.now()
};
delete finalJson.speakers;

fs.writeFileSync(outFile, JSON.stringify(finalJson, null, 4), 'utf8');

console.log('bots.json genere :');
console.log('  bots statiques :', outBots.filter(b => !b.traveler).length);
console.log('  bots voyageurs :', outBots.filter(b => b.traveler).length);
console.log('  bots pecheurs :', outBots.filter(b => b.fisher).length);
console.log('  bots paysans :', outBots.filter(b => b.farmer).length);
console.log('  bots bucherons :', outBots.filter(b => b.lumberjack).length);
console.log('  bots marchands :', outBots.filter(b => b.merchant).length);
console.log('  bots combattants :', outBots.filter(b => b.mobFighter).length);
console.log('  bots voyages :', outBots.filter(b => b.zaapTraveler).length);
console.log('  zaps :', zaapMaps.length);
console.log('  conversations locales : 0');
console.log('  conversations Incarnam : 0');
console.log('  cartes avec edges :', Object.keys(outTravelEdges).length);
