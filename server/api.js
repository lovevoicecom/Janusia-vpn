'use strict';
/*
 * Janusia VPN - backend API (Node.js 18+, zero npm dependencies).
 * Runs on the SAME Linux machine as WireGuard. It listens on 127.0.0.1 only;
 * Caddy (HTTPS, free certificates) sits in front of it.
 *
 * What it really does:
 *  - verifies the user's Supabase login token
 *  - creates / lists / deletes WireGuard peers with the `wg` command
 *  - reports REAL status from `wg show` (latest handshake, bytes) - nothing is simulated
 */
const http = require('http');
const fs = require('fs');
const os = require('os');
const path = require('path');
const crypto = require('crypto');
const { spawn } = require('child_process');

const PORT = parseInt(process.env.PORT || '8787', 10);
const SUPABASE_URL = (process.env.SUPABASE_URL || '').replace(/\/+$/, '');
const SUPABASE_ANON_KEY = process.env.SUPABASE_ANON_KEY || '';
const WG_IFACE = process.env.WG_IFACE || 'wg0';
const WG_ENDPOINT = process.env.WG_ENDPOINT || ''; // host:port that clients connect to
const WG_DNS = process.env.WG_DNS || '1.1.1.1, 1.0.0.1';
const SUBNET = process.env.WG_SUBNET_PREFIX || '10.66.66'; // server is .1
const MAX_DEVICES = parseInt(process.env.MAX_DEVICES_PER_USER || '3', 10);
const ORIGINS = (process.env.ALLOWED_ORIGINS || '').split(',').map((s) => s.trim()).filter(Boolean);
const DATA_DIR = process.env.DATA_DIR || '/var/lib/janusia';
const DB_FILE = path.join(DATA_DIR, 'peers.json');

if (!SUPABASE_URL || !SUPABASE_ANON_KEY || !WG_ENDPOINT) {
  console.error('Missing SUPABASE_URL, SUPABASE_ANON_KEY or WG_ENDPOINT in environment.');
  process.exit(1);
}
fs.mkdirSync(DATA_DIR, { recursive: true, mode: 0o700 });

/* ---------- small helpers ---------- */
function run(cmd, args, input) {
  return new Promise((resolve, reject) => {
    const p = spawn(cmd, args, { stdio: ['pipe', 'pipe', 'pipe'] });
    let out = '';
    let err = '';
    p.stdout.on('data', (d) => (out += d));
    p.stderr.on('data', (d) => (err += d));
    p.on('error', reject);
    p.on('close', (code) =>
      code === 0 ? resolve(out.trim()) : reject(new Error(`${cmd} ${args[0] || ''} failed: ${err.trim()}`))
    );
    if (input !== undefined) p.stdin.write(input);
    p.stdin.end();
  });
}

let queue = Promise.resolve(); // one change at a time (no IP races)
function serial(fn) {
  const next = queue.then(fn, fn);
  queue = next.catch(() => {});
  return next;
}

function loadDb() {
  try {
    return JSON.parse(fs.readFileSync(DB_FILE, 'utf8'));
  } catch (e) {
    return { peers: [] };
  }
}
function saveDb(db) {
  const tmp = DB_FILE + '.tmp';
  fs.writeFileSync(tmp, JSON.stringify(db, null, 2), { mode: 0o600 });
  fs.renameSync(tmp, DB_FILE);
}

function tmpPskFile(psk) {
  const dir = fs.existsSync('/dev/shm') ? '/dev/shm' : os.tmpdir();
  const f = path.join(dir, 'janusia-' + crypto.randomBytes(8).toString('hex'));
  fs.writeFileSync(f, psk + '\n', { mode: 0o600 });
  return f;
}

async function applyPeer(p) {
  const f = tmpPskFile(p.psk);
  try {
    await run('wg', ['set', WG_IFACE, 'peer', p.publicKey, 'preshared-key', f, 'allowed-ips', p.ip + '/32']);
  } finally {
    try { fs.unlinkSync(f); } catch (e) { /* ignore */ }
  }
}

let serverPub = '';
async function getServerPub() {
  if (!serverPub) serverPub = await run('wg', ['show', WG_IFACE, 'public-key']);
  return serverPub;
}

async function wgDump() {
  const out = await run('wg', ['show', WG_IFACE, 'dump']);
  const map = {};
  out.split('\n').slice(1).forEach((line) => {
    const c = line.split('\t');
    if (c.length >= 7) map[c[0]] = { handshake: parseInt(c[4], 10) || 0, rx: parseInt(c[5], 10) || 0, tx: parseInt(c[6], 10) || 0 };
  });
  return map;
}

/* ---------- auth (Supabase) ---------- */
const tokenCache = new Map();
async function authUser(req) {
  const m = /^Bearer (.+)$/.exec(req.headers['authorization'] || '');
  if (!m) return null;
  const token = m[1];
  const hit = tokenCache.get(token);
  if (hit && hit.exp > Date.now()) return hit.user;
  let r;
  try {
    r = await fetch(SUPABASE_URL + '/auth/v1/user', {
      headers: { apikey: SUPABASE_ANON_KEY, Authorization: 'Bearer ' + token },
    });
  } catch (e) {
    return null;
  }
  if (!r.ok) return null;
  const u = await r.json();
  if (!u || !u.id) return null;
  const user = { id: u.id, email: u.email || '' };
  tokenCache.set(token, { user, exp: Date.now() + 30000 });
  if (tokenCache.size > 500) tokenCache.clear();
  return user;
}

/* ---------- rate limit ---------- */
const hits = new Map();
function limited(ip) {
  const now = Date.now();
  const e = hits.get(ip) || { n: 0, t: now };
  if (now - e.t > 60000) { e.n = 0; e.t = now; }
  e.n += 1;
  hits.set(ip, e);
  if (hits.size > 5000) hits.clear();
  return e.n > 90;
}

/* ---------- http plumbing ---------- */
function cors(req, res) {
  const o = req.headers.origin;
  if (o && ORIGINS.includes(o)) {
    res.setHeader('Access-Control-Allow-Origin', o);
    res.setHeader('Vary', 'Origin');
    res.setHeader('Access-Control-Allow-Headers', 'Authorization, Content-Type');
    res.setHeader('Access-Control-Allow-Methods', 'GET, POST, DELETE, OPTIONS');
  }
}
function send(req, res, code, obj) {
  cors(req, res);
  res.writeHead(code, { 'Content-Type': 'application/json', 'Cache-Control': 'no-store' });
  res.end(JSON.stringify(obj));
}
function readBody(req) {
  return new Promise((resolve, reject) => {
    let s = '';
    req.on('data', (d) => {
      s += d;
      if (s.length > 10000) { reject(new Error('Body too large')); req.destroy(); }
    });
    req.on('end', () => {
      if (!s) return resolve({});
      try { resolve(JSON.parse(s)); } catch (e) { reject(new Error('Invalid JSON')); }
    });
  });
}

function publicPeer(p, live) {
  const l = live[p.publicKey] || { handshake: 0, rx: 0, tx: 0 };
  const online = l.handshake > 0 && Date.now() / 1000 - l.handshake < 180;
  return {
    id: p.id,
    name: p.name,
    ip: p.ip,
    createdAt: p.createdAt,
    online,
    lastHandshake: l.handshake ? new Date(l.handshake * 1000).toISOString() : null,
    rxBytes: l.rx, // bytes received by the server from this device
    txBytes: l.tx, // bytes sent by the server to this device
  };
}

async function createPeer(user, name) {
  return serial(async () => {
    const db = loadDb();
    const mine = db.peers.filter((p) => p.userId === user.id);
    if (mine.length >= MAX_DEVICES) {
      const e = new Error(`Device limit reached (${MAX_DEVICES}). Delete a device first.`);
      e.status = 409;
      throw e;
    }
    const used = new Set(db.peers.map((p) => p.ip));
    let ip = null;
    for (let i = 2; i <= 254; i++) {
      if (!used.has(`${SUBNET}.${i}`)) { ip = `${SUBNET}.${i}`; break; }
    }
    if (!ip) { const e = new Error('Server is full.'); e.status = 503; throw e; }

    const priv = await run('wg', ['genkey']);
    const pub = await run('wg', ['pubkey'], priv + '\n');
    const psk = await run('wg', ['genpsk']);
    const peer = { id: crypto.randomUUID(), userId: user.id, email: user.email, name, publicKey: pub, psk, ip, createdAt: new Date().toISOString() };
    await applyPeer(peer);
    db.peers.push(peer);
    saveDb(db);

    const config = [
      '[Interface]',
      `PrivateKey = ${priv}`,
      `Address = ${ip}/32`,
      `DNS = ${WG_DNS}`,
      '',
      '[Peer]',
      `PublicKey = ${await getServerPub()}`,
      `PresharedKey = ${psk}`,
      `Endpoint = ${WG_ENDPOINT}`,
      'AllowedIPs = 0.0.0.0/0, ::/0',
      'PersistentKeepalive = 25',
      '',
    ].join('\n');
    return { id: peer.id, name, ip, config }; // private key is NOT stored on the server
  });
}

async function deletePeer(user, id) {
  return serial(async () => {
    const db = loadDb();
    const idx = db.peers.findIndex((p) => p.id === id && p.userId === user.id);
    if (idx < 0) { const e = new Error('Device not found.'); e.status = 404; throw e; }
    const [p] = db.peers.splice(idx, 1);
    try { await run('wg', ['set', WG_IFACE, 'peer', p.publicKey, 'remove']); } catch (e) { /* already gone */ }
    saveDb(db);
  });
}

const server = http.createServer(async (req, res) => {
  try {
    const ip = (req.headers['x-forwarded-for'] || req.socket.remoteAddress || '').split(',')[0].trim();
    if (req.method === 'OPTIONS') { cors(req, res); res.writeHead(204); return res.end(); }
    if (limited(ip)) return send(req, res, 429, { error: 'Too many requests. Try again in a minute.' });

    const url = new URL(req.url, 'http://localhost');
    if (req.method === 'GET' && url.pathname === '/health') {
      let wg = false;
      try { await run('wg', ['show', WG_IFACE, 'public-key']); wg = true; } catch (e) { /* down */ }
      return send(req, res, wg ? 200 : 503, { ok: wg, wireguard: wg });
    }
    if (!url.pathname.startsWith('/api/')) return send(req, res, 404, { error: 'Not found' });

    const user = await authUser(req);
    if (!user) return send(req, res, 401, { error: 'Please log in again.' });

    if (req.method === 'GET' && url.pathname === '/api/peers') {
      const live = await wgDump();
      const mine = loadDb().peers.filter((p) => p.userId === user.id).map((p) => publicPeer(p, live));
      return send(req, res, 200, { devices: mine, maxDevices: MAX_DEVICES });
    }
    if (req.method === 'POST' && url.pathname === '/api/peers') {
      const body = await readBody(req);
      const name = String(body.name || 'My device').replace(/[\u0000-\u001f<>]/g, '').trim().slice(0, 40) || 'My device';
      return send(req, res, 201, await createPeer(user, name));
    }
    const m = /^\/api\/peers\/([0-9a-f-]{36})$/.exec(url.pathname);
    if (req.method === 'DELETE' && m) {
      await deletePeer(user, m[1]);
      return send(req, res, 200, { ok: true });
    }
    return send(req, res, 404, { error: 'Not found' });
  } catch (e) {
    console.error(e.message);
    return send(req, res, e.status || 500, { error: e.status ? e.message : 'Server error. Check the server logs.' });
  }
});

(async () => {
  // Re-apply saved peers (idempotent) so devices keep working after a reboot.
  const db = loadDb();
  for (const p of db.peers) {
    try { await applyPeer(p); } catch (e) { console.error('Could not restore peer', p.name, e.message); }
  }
  server.listen(PORT, '127.0.0.1', () => console.log(`Janusia API on 127.0.0.1:${PORT}, ${db.peers.length} peers restored`));
})();
