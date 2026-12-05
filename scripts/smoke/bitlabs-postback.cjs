#!/usr/bin/env node
/*
 * Sends a BitLabs server-to-server callback to the local backend, signed exactly like BitLabs does it
 * (spec 7.3): HEX HMAC-SHA1 of the full callback URL (scheme, host, port, path and query, without "&hash=..."),
 * keyed with the BitLabs App Secret, appended as the last parameter "&hash=<hex>".
 *
 * The URL that is signed starts with APP_PUBLIC_API_BASE_URL, because the backend verifies against
 * app.networks.public-base-url + the raw request URI. The request is sent to that same URL.
 *
 * Usage (values from the repository .env unless given on the command line):
 *   node scripts/smoke/bitlabs-postback.cjs --uid <22-char offerwall uid> --tx <tx> --usd 1.50 \
 *        [--type COMPLETE] [--ref <original tx>] [--val 1050] [--state COMPLETED] [--delay 3] [--offer-id 42] \
 *        [--base http://localhost:8088] [--secret <app secret>] [--code bitlabs] [--print] [--ipv6]
 *
 * --print   only prints the signed URL (e.g. to paste it into a browser or curl), does not send it
 * --ipv6    connect over IPv6 (default IPv4, so the source address is 127.0.0.1 for a localhost base URL)
 * Exit code 0 when the backend answered 200, 1 otherwise. No dependencies besides Node.js.
 */
'use strict';
const crypto = require('crypto');
const fs = require('fs');
const path = require('path');

function readDotEnv(file) {
  const out = {};
  if (!fs.existsSync(file)) return out;
  for (const line of fs.readFileSync(file, 'utf8').split('\n')) {
    const m = /^([A-Z0-9_]+)=(.*)$/.exec(line.trim());
    if (m) out[m[1]] = m[2].replace(/^"(.*)"$/, '$1');
  }
  return out;
}

function parseArgs(argv) {
  const args = {};
  for (let i = 0; i < argv.length; i++) {
    const a = argv[i];
    if (!a.startsWith('--')) throw new Error(`unexpected argument ${a}`);
    const key = a.slice(2);
    if (key === 'print' || key === 'ipv6') { args[key] = true; continue; }
    if (i + 1 >= argv.length) throw new Error(`missing value for ${a}`);
    args[key] = argv[++i];
  }
  return args;
}

/** BitLabs' scheme: hex(HMAC-SHA1(secret, urlWithoutHash)). */
function sign(urlWithoutHash, secret) {
  return crypto.createHmac('sha1', secret).update(urlWithoutHash, 'utf8').digest('hex');
}

/** Builds the callback URL in the parameter order of the dashboard template (spec 7.3) and appends the hash. */
function buildSignedUrl({ base, code, params, secret }) {
  const order = ['uid', 'tx', 'ref', 'type', 'usd', 'val', 'state', 'delay', 'offer_id'];
  const query = order
    .filter((k) => params[k] !== undefined && params[k] !== null)
    .map((k) => `${k}=${encodeURIComponent(String(params[k]))}`)
    .join('&');
  const unsigned = `${base.replace(/\/+$/, '')}/api/public/postback/${code}?${query}`;
  return `${unsigned}&hash=${sign(unsigned, secret)}`;
}

function send(url, { ipv6 = false } = {}) {
  const u = new URL(url);
  const lib = u.protocol === 'https:' ? require('https') : require('http');
  return new Promise((resolve, reject) => {
    const req = lib.get(url, { family: ipv6 ? 6 : 4, headers: { 'User-Agent': 'BitLabs-smoke-signer' } }, (res) => {
      let body = '';
      res.setEncoding('utf8');
      res.on('data', (c) => { body += c; });
      res.on('end', () => resolve({ status: res.statusCode, body }));
    });
    req.on('error', reject);
    req.setTimeout(30000, () => req.destroy(new Error('timeout')));
  });
}

async function main() {
  const repoEnv = readDotEnv(path.resolve(__dirname, '../../.env'));
  const args = parseArgs(process.argv.slice(2));
  const secret = args.secret || process.env.BITLABS_APP_SECRET || repoEnv.BITLABS_APP_SECRET;
  const base = args.base || process.env.APP_PUBLIC_API_BASE_URL || repoEnv.APP_PUBLIC_API_BASE_URL || 'http://localhost:8088';
  if (!secret) throw new Error('BITLABS_APP_SECRET is not set (.env or --secret)');
  if (!args.tx || args.usd === undefined) throw new Error('--tx and --usd are required');
  const url = buildSignedUrl({
    base,
    code: args.code || 'bitlabs',
    secret,
    params: { uid: args.uid, tx: args.tx, ref: args.ref, type: args.type, usd: args.usd, val: args.val,
      state: args.state, delay: args.delay, offer_id: args['offer-id'] },
  });
  console.log(url);
  if (args.print) return 0;
  const res = await send(url, { ipv6: args.ipv6 });
  console.log(`HTTP ${res.status} ${res.body}`);
  return res.status === 200 ? 0 : 1;
}

module.exports = { sign, buildSignedUrl, send, readDotEnv };

if (require.main === module) {
  main().then((code) => process.exit(code), (err) => { console.error(err.message); process.exit(2); });
}
