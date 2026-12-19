'use strict';

const { loadConfig } = require('./config');
const { createApp } = require('./app');

const config = loadConfig();
const app = createApp({ config });

app.listen(config.port, () => {
  console.log(`[dofus-poto] Dofus-poto écoute sur http://0.0.0.0:${config.port}`);
  console.log(`[dofus-poto] Configuration : ${config.configPath}`);
  if (config.isDefaultPassword) {
    console.warn('[dofus-poto] ATTENTION : mot de passe admin par défaut (admin). Définissez DOFUS_POTO_PASSWORD.');
  }
});
