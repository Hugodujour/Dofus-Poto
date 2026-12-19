'use strict';

const mysql = require('mysql2/promise');

const SPELL_COLUMNS = [
  'id',
  'nom',
  'sprite',
  'spriteInfos',
  'lvl1',
  'lvl2',
  'lvl3',
  'lvl4',
  'lvl5',
  'lvl6',
  'effectTarget',
  'type',
  'duration',
  'invalid_state',
  'needed_state',
];

const SELECT_SPELLS = `SELECT ${SPELL_COLUMNS.join(', ')} FROM sorts`;

function normalizeRow(row) {
  if (!row) return null;
  return {
    id: Number(row.id),
    nom: String(row.nom ?? ''),
    sprite: Number(row.sprite),
    spriteInfos: String(row.spriteInfos ?? ''),
    lvl1: String(row.lvl1 ?? ''),
    lvl2: String(row.lvl2 ?? ''),
    lvl3: String(row.lvl3 ?? ''),
    lvl4: String(row.lvl4 ?? ''),
    lvl5: String(row.lvl5 ?? ''),
    lvl6: String(row.lvl6 ?? ''),
    effectTarget: String(row.effectTarget ?? ''),
    type: Number(row.type),
    duration: Number(row.duration),
    invalid_state: String(row.invalid_state ?? ''),
    needed_state: String(row.needed_state ?? ''),
  };
}

class SpellStore {
  constructor(dbConfig = {}) {
    this.dbConfig = dbConfig;
    this.pool = null;
  }

  getPool() {
    if (!this.pool) {
      this.pool = mysql.createPool({
        host: this.dbConfig.host || '127.0.0.1',
        port: this.dbConfig.port || 3306,
        user: this.dbConfig.user || 'starloco',
        password: this.dbConfig.password || '',
        database: this.dbConfig.database || 'starloco_game',
        charset: 'utf8mb4',
        waitForConnections: true,
        connectionLimit: 4,
      });
    }
    return this.pool;
  }

  async loadAll() {
    const [rows] = await this.getPool().query(`${SELECT_SPELLS} ORDER BY id ASC`);
    return rows.map(normalizeRow);
  }

  async get(id) {
    const [rows] = await this.getPool().query(`${SELECT_SPELLS} WHERE id = ? LIMIT 1`, [id]);
    return rows.length ? normalizeRow(rows[0]) : null;
  }

  async update(spell) {
    const result = await this.getPool().execute(
      `UPDATE sorts SET
        nom = ?, sprite = ?, spriteInfos = ?, lvl1 = ?, lvl2 = ?, lvl3 = ?,
        lvl4 = ?, lvl5 = ?, lvl6 = ?, effectTarget = ?, type = ?, duration = ?,
        invalid_state = ?, needed_state = ?
       WHERE id = ?`,
      [
        spell.nom,
        spell.sprite,
        spell.spriteInfos,
        spell.lvl1,
        spell.lvl2,
        spell.lvl3,
        spell.lvl4,
        spell.lvl5,
        spell.lvl6,
        spell.effectTarget,
        spell.type,
        spell.duration,
        spell.invalid_state,
        spell.needed_state,
        spell.id,
      ],
    );
    return result.affectedRows;
  }

  async close() {
    if (this.pool) {
      await this.pool.end();
      this.pool = null;
    }
  }
}

module.exports = { SpellStore, normalizeRow, SPELL_COLUMNS };
