'use strict';

const fs = require('fs');
const path = require('path');
const crypto = require('crypto');

function readDbPassword(env) {
  if (env.STARLOCO_DB_PASSWORD) return env.STARLOCO_DB_PASSWORD;
  const passwordFile = env.STARLOCO_DB_PASSWORD_FILE;
  if (passwordFile) {
    try {
      return fs.readFileSync(passwordFile, 'utf8').trim();
    } catch (err) {
      throw new Error(`Impossible de lire le secret de base de données ${passwordFile} : ${err.message}`);
    }
  }
  // Développement local : utilise le secret généré par la stack Docker si présent.
  const localSecret = path.resolve(__dirname, '..', '..', 'starloco-docker', 'secrets', 'starloco_db_password.secret');
  try {
    return fs.readFileSync(localSecret, 'utf8').trim();
  } catch (err) {
    return '';
  }
}

function loadConfig(env = process.env) {
  const localDefault = path.resolve(__dirname, '..', '..', 'starloco-docker', 'bot', 'bots.json');
  const localServerDefault = path.resolve(__dirname, '..', '..', 'starloco-docker', 'server-settings', 'server.json');
  const localMapSwfDefault = path.resolve(
    __dirname, '..', '..', 'client-dofus-retro-1.39.8', 'resources', 'app', 'retroclient', 'data', 'maps',
  );
  const localLangDefault = path.resolve(__dirname, '..', '..', 'starloco-docker', 'web', 'public', 'lang');
  const serverConfigPath = env.SERVER_CONFIG_PATH || localServerDefault;
  const spellReloadDefault = path.join(path.dirname(serverConfigPath), 'spells-reload.json');
  const hdvReseedDefault = path.join(path.dirname(serverConfigPath), 'hdv-reseed.json');
  const spellLangVersionDefault = path.join(path.dirname(serverConfigPath), 'spells-lang-version.txt');
  const langDir = env.LANG_DIR || localLangDefault;
  const password = env.ADMIN_PASSWORD || 'admin';
  return {
    port: Number.parseInt(env.PORT || '3000', 10),
    configPath: env.BOTS_CONFIG_PATH || localDefault,
    serverConfigPath,
    botChatDir: env.BOT_CHAT_DIR || path.resolve(__dirname, '..', '..', 'starloco-docker', 'bot-chat'),
    spellReloadPath: env.SPELLS_RELOAD_PATH || spellReloadDefault,
    hdvReseedPath: env.HDV_RESESEED_PATH || hdvReseedDefault,
    spellsLangVersionPath: env.SPELLS_LANG_VERSION_PATH || spellLangVersionDefault,
    langDir,
    versionsFrPath: path.join(langDir, 'versions_fr.txt'),
    spellsSwfTemplatePath: path.join(langDir, 'swf', 'spells_fr_1162.swf'),
    mapSwfDir: env.MAP_SWF_DIR || localMapSwfDefault,
    adminUser: env.ADMIN_USER || 'admin',
    adminPassword: password,
    isDefaultPassword: password === 'admin',
    sessionSecret: env.SESSION_SECRET || crypto.randomBytes(32).toString('hex'),
    nodeEnv: env.NODE_ENV || 'development',
    db: {
      host: env.MARIADB_HOST || '127.0.0.1',
      port: Number.parseInt(env.MARIADB_PORT || '3306', 10),
      user: env.STARLOCO_DB_USER || 'starloco',
      password: readDbPassword(env),
      database: env.MARIADB_DATABASE || 'starloco_game',
    },
  };
}

module.exports = { loadConfig };
