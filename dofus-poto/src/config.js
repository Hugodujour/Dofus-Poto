'use strict';

const path = require('path');
const crypto = require('crypto');

function loadConfig(env = process.env) {
  const localDefault = path.resolve(__dirname, '..', '..', 'starloco-docker', 'bot', 'bots.json');
  const localServerDefault = path.resolve(__dirname, '..', '..', 'starloco-docker', 'server-settings', 'server.json');
  const password = env.ADMIN_PASSWORD || 'admin';
  return {
    port: Number.parseInt(env.PORT || '3000', 10),
    configPath: env.BOTS_CONFIG_PATH || localDefault,
    serverConfigPath: env.SERVER_CONFIG_PATH || localServerDefault,
    adminUser: env.ADMIN_USER || 'admin',
    adminPassword: password,
    isDefaultPassword: password === 'admin',
    sessionSecret: env.SESSION_SECRET || crypto.randomBytes(32).toString('hex'),
    nodeEnv: env.NODE_ENV || 'development',
  };
}

module.exports = { loadConfig };
