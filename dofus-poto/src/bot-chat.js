'use strict';

const fsp = require('fs').promises;
const path = require('path');
const crypto = require('crypto');

function statePath(dir) {
  return path.join(dir, 'bot-chat-state.json');
}

function commandPath(dir) {
  return path.join(dir, 'bot-chat-command.json');
}

async function readState(dir) {
  if (!dir) return null;
  try {
    const raw = await fsp.readFile(statePath(dir), 'utf8');
    const parsed = JSON.parse(raw);
    return parsed && typeof parsed === 'object' ? parsed : null;
  } catch (err) {
    return null;
  }
}

async function writeCommand(dir, action, extra = {}) {
  if (!dir) throw new Error('Dossier de donnees bot-chat non configure.');
  await fsp.mkdir(dir, { recursive: true });
  const command = {
    nonce: crypto.randomBytes(8).toString('hex'),
    action,
    requestedAt: Date.now(),
    ...extra,
  };
  const target = commandPath(dir);
  const tmp = `${target}.tmp-${process.pid}-${crypto.randomBytes(4).toString('hex')}`;
  await fsp.writeFile(tmp, JSON.stringify(command, null, 2), 'utf8');
  try {
    await fsp.rename(tmp, target);
  } catch (err) {
    await fsp.writeFile(target, JSON.stringify(command, null, 2), 'utf8');
    await fsp.unlink(tmp).catch(() => {});
  }
  return command;
}

async function forgetConversation(dir, conversationKey) {
  const key = String(conversationKey || '').trim();
  if (!key) throw new Error('Conversation introuvable.');
  return writeCommand(dir, 'forget', { conversationKey: key });
}

async function forgetAll(dir) {
  return writeCommand(dir, 'forget-all');
}

async function testModel(fetchImpl, botChatSettings, prompt) {
  const settings = botChatSettings || {};
  const base = String(settings.url || '').replace(/\/+$/, '');
  const model = String(settings.model || '').trim();
  const text = String(prompt || '').trim();
  if (!base) throw new Error('URL Ollama vide dans les reglages serveur.');
  if (!model) throw new Error('Modele Ollama vide dans les reglages serveur.');
  if (!text) throw new Error('Ecrivez un message a tester.');
  if (text.length > 500) throw new Error('Le message de test ne doit pas depasser 500 caracteres.');
  const body = {
    model,
    stream: false,
    keep_alive: '5m',
    messages: [
      {
        role: 'system',
        content: 'Tu es un bot de Dofus Retro (Incarnam). Reponds en francais, en une ou deux phrases courtes, dans ton personnage.',
      },
      { role: 'user', content: text },
    ],
    options: {
      temperature: Number.isFinite(Number(settings.temperature)) ? Number(settings.temperature) : 0.8,
      top_p: 0.9,
      num_predict: 120,
      num_ctx: 2048,
      num_gpu: Number.isFinite(Number(settings.gpuLayers)) ? Number(settings.gpuLayers) : 99,
    },
  };
  const response = await fetchImpl(`${base}/api/chat`, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    signal: AbortSignal.timeout(30000),
    body: JSON.stringify(body),
  });
  if (!response.ok) throw new Error(`Ollama a repondu HTTP ${response.status}`);
  const data = await response.json();
  const content = data && data.message && data.message.content ? String(data.message.content) : '';
  if (!content.trim()) throw new Error('Reponse vide du modele.');
  return content.trim();
}

module.exports = {
  readState,
  writeCommand,
  forgetConversation,
  forgetAll,
  testModel,
};
