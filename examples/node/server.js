/**
 * OmniGateway SMS - small Node.js server (Node 18+, no packages to install).
 *
 * 1. Run:  node server.js
 * 2. Open the setup link it prints.
 * 3. Scan the QR code with the app. Done.
 *
 * On a real domain, also set PUBLIC_URL, for example PUBLIC_URL=https://example.com
 * Queue an SMS:  POST /send  { "to": "+447700900123", "message": "Hello" }  (with the token)
 *
 * The queue is kept in memory to stay easy to read. Use your own database in production.
 */
const http = require('node:http');
const crypto = require('node:crypto');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');

/** From SMS_GATEWAY_TOKEN, or made on first start and kept in a private file. */
function loadToken() {
  if (process.env.SMS_GATEWAY_TOKEN) return process.env.SMS_GATEWAY_TOKEN;
  const file = path.join(__dirname, '.sms-gateway-token');
  if (!fs.existsSync(file)) {
    fs.writeFileSync(file, `ogw_${crypto.randomBytes(24).toString('hex')}`, { mode: 0o600 });
  }
  return fs.readFileSync(file, 'utf8').trim();
}

/** This computer's address on the local network, so a phone on the same Wi-Fi can reach it. */
function localAddress() {
  const all = Object.values(os.networkInterfaces()).flat().filter((a) => a.family === 'IPv4' && !a.internal);
  return (all.find((a) => a.address.startsWith('192.168.')) || all[0] || { address: 'localhost' }).address;
}

const TOKEN = loadToken();
const PORT = Number(process.env.PORT || 3000);
const STATUSES = ['sent', 'failed', 'unknown', 'delivered', 'undelivered'];
const PUBLIC_URL = (process.env.PUBLIC_URL || `http://${localAddress()}:${PORT}`).replace(/\/+$/, '');
// Only someone who can see this server's output gets the setup link
const SETUP_KEY = crypto.createHmac('sha256', TOKEN).update('setup').digest('hex').slice(0, 32);
const jobs = new Map();
let lastSeen = 0;

function sameText(a, b) {
  const hash = (value) => crypto.createHash('sha256').update(value).digest();
  return crypto.timingSafeEqual(hash(a), hash(b));
}

/** Accepts any of the three login methods offered by the app. */
function tokenOk(req) {
  const bearer = /^Bearer\s+(.+)$/i.exec(req.headers.authorization || '');
  const given = req.headers['x-gateway-token'] || req.headers['x-api-key'] || (bearer && bearer[1]) || '';
  return sameText(TOKEN, given);
}

function setupPage() {
  const setup = JSON.stringify({ server_url: `${PUBLIC_URL}/sms-gateway`, token: TOKEN }).replace(/</g, '\\u003c');
  return fs.readFileSync(path.join(__dirname, 'setup.html'), 'utf8')
    .replace('__SETUP__', () => setup)
    .replace('__STATUS__', `/setup/status?key=${SETUP_KEY}`)
    .replace('__QR_JS__', '/qrcode.js');
}

function queueSms(to, message) {
  const id = crypto.randomUUID();
  jobs.set(id, { id, recipient: to, message, status: 'pending', error: null });
  return id;
}

async function readJson(req) {
  let raw = '';
  for await (const chunk of req) {
    raw += chunk;
    if (raw.length > 100_000) throw new Error('Body too large');
  }
  return JSON.parse(raw || '{}');
}

const server = http.createServer(async (req, res) => {
  const reply = (code, data) => {
    res.writeHead(code, { 'Content-Type': 'application/json' });
    res.end(JSON.stringify(data));
  };
  try {
    const url = new URL(req.url, 'http://localhost');

    if (url.pathname === '/qrcode.js') {
      res.writeHead(200, { 'Content-Type': 'text/javascript' });
      return res.end(fs.readFileSync(path.join(__dirname, 'qrcode.js')));
    }
    if (url.pathname === '/setup' || url.pathname === '/setup/status') {
      if (!sameText(SETUP_KEY, url.searchParams.get('key') || '')) {
        return reply(403, { error: 'Use the setup link printed when the server starts' });
      }
      if (url.pathname === '/setup/status') return reply(200, { last_seen: lastSeen });
      res.writeHead(200, {
        'Content-Type': 'text/html; charset=utf-8', 'Cache-Control': 'no-store',
        'Referrer-Policy': 'no-referrer', 'X-Frame-Options': 'DENY',
      });
      return res.end(setupPage());
    }

    if (!tokenOk(req)) return reply(401, { error: 'Unauthorized' });

    // Your own app queues an SMS
    if (url.pathname === '/send' && req.method === 'POST') {
      const { to, message } = await readJson(req);
      if (!to || !message) return reply(422, { error: 'to and message are required' });
      return reply(201, { id: queueSms(String(to), String(message)) });
    }
    if (url.pathname !== '/sms-gateway') return reply(404, { error: 'Not found' });

    // The phone reports what happened to an SMS
    if (req.method === 'POST') {
      const { job_id, status, error } = await readJson(req);
      if (!STATUSES.includes(status)) return reply(422, { error: 'Invalid status' });
      const job = jobs.get(job_id);
      if (job) Object.assign(job, { status, error: error || null });
      console.log(`SMS ${job_id}: ${status}${error ? ` (${error})` : ''}`);
      return reply(200, { success: true });
    }

    lastSeen = Date.now();

    // "Test connection" in the app: never hand out a real SMS
    if (url.searchParams.has('test')) return reply(200, { has_job: false });

    // The phone asks for the next SMS
    const job = [...jobs.values()].find((j) => j.status === 'pending');
    if (!job) return reply(200, { has_job: false });
    job.status = 'processing';
    return reply(200, { has_job: true, job: { id: job.id, recipient: job.recipient, message: job.message } });
  } catch (err) {
    return reply(400, { error: err.message });
  }
});

server.listen(PORT, () => console.log(`Open this link and scan the QR code with the app:\n${PUBLIC_URL}/setup?key=${SETUP_KEY}`));
