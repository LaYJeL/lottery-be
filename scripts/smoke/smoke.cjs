#!/usr/bin/env node
/*
 * Joint full-stack smoke test (spec 13, FE item 5) against a LOCAL stack only:
 * docker-compose infrastructure (lottery-db, Keycloak), the backend on :8088 and the frontend on :5173.
 * See scripts/smoke/README.md for the setup. Uses the globally installed `playwright` package (no new dependency).
 *
 *   node scripts/smoke/smoke.cjs                 # full scenario, output in <os temp dir>/lottery-smoke
 *   SMOKE_OUT=/tmp/smoke node scripts/smoke/smoke.cjs
 *
 * It changes the LOCAL database directly in three places (documented in the README): it moves hold_until into the
 * past (hold release), and moves the test user's users.created_at / conversions.created_at 46 days back (redemption
 * eligibility). Never point it at a shared or production environment.
 *
 * Every check is logged as PASS/FAIL to stdout and $SMOKE_OUT/smoke.log; screenshots go to $SMOKE_OUT/*.png.
 * Exit code: 0 when every check passed, 1 otherwise.
 */
'use strict';
const fs = require('fs');
const os = require('os');
const path = require('path');
const { execFileSync } = require('child_process');
const { chromium } = loadPlaywright();
const { buildSignedUrl, send, readDotEnv } = require('./bitlabs-postback.cjs');

const env = { ...readDotEnv(path.resolve(__dirname, '../../.env')), ...process.env };
const FE = (env.SMOKE_FE_URL || 'http://localhost:5173').replace(/\/$/, '');
const API = (env.SMOKE_API_URL || 'http://localhost:8088').replace(/\/$/, '');
const PUBLIC_BASE = env.APP_PUBLIC_API_BASE_URL || API;
const OUT = env.SMOKE_OUT || path.join(os.tmpdir(), 'lottery-smoke');
const DB_CONTAINER = env.SMOKE_DB_CONTAINER || 'lottery-db';
const RUN = Date.now().toString(36);              // makes ids unique, so the script can run again on the same stack
const PHONE = env.SMOKE_USER_PHONE || '+380501234567';
const GENERIC_SECRET_REF = 'smokegen';
const VIEWPORT = { width: 1280, height: 860 };
const MOBILE = { width: 390, height: 844 };
const MAX_REAUTH = 1;                             // sign-in-again rounds per redemption before giving up

/**
 * Node's require() does not search the global npm prefix (only NODE_PATH and ~/.node_modules), so a global
 * `npm install -g playwright` alone is not enough: fall back to `npm root -g` explicitly.
 */
function loadPlaywright() {
  try {
    return require('playwright');
  } catch (err) {
    if (err.code !== 'MODULE_NOT_FOUND') throw err;
  }
  let globalRoot = '';
  try {
    globalRoot = execFileSync('npm', ['root', '-g'], { encoding: 'utf8' }).trim();
    return require(path.join(globalRoot, 'playwright'));
  } catch (err) {
    console.error(`playwright not found (NODE_PATH, local node_modules${globalRoot ? ', ' + globalRoot : ''}).\n`
      + 'Install it once: npm install -g playwright && npx playwright install chromium\n'
      + 'or point NODE_PATH at the folder that contains it: NODE_PATH="$(npm root -g)" node scripts/smoke/smoke.cjs');
    process.exit(2);
  }
}

fs.mkdirSync(OUT, { recursive: true });
const LOG = path.join(OUT, 'smoke.log');
fs.writeFileSync(LOG, `smoke run ${RUN} ${new Date().toISOString()}\n`);
const results = [];
const serverErrors = [];

function log(msg) {
  const line = `[${new Date().toISOString().slice(11, 19)}] ${msg}`;
  console.log(line);
  fs.appendFileSync(LOG, line + '\n');
}

function check(name, ok, detail = '') {
  results.push({ name, ok: !!ok, detail });
  log(`${ok ? 'PASS' : 'FAIL'} ${name}${detail ? ' :: ' + detail : ''}`);
  return !!ok;
}

async function step(name, fn) {
  log(`--- ${name}`);
  try {
    return await fn();
  } catch (err) {
    check(`${name} (completed without exception)`, false, String(err && err.stack || err).split('\n').slice(0, 4).join(' | '));
    return undefined;
  }
}

function sql(query) {
  const user = env.POSTGRES_USER || 'lottery_user';
  const db = env.POSTGRES_DB || 'lottery_db';
  return execFileSync('docker', ['exec', '-i', DB_CONTAINER, 'psql', '-U', user, '-d', db, '-At', '-F', '|', '-v',
    'ON_ERROR_STOP=1', '-c', query], { encoding: 'utf8' }).trim();
}

function claims(token) {
  return JSON.parse(Buffer.from(token.split('.')[1], 'base64url').toString('utf8'));
}

async function api(token, method, p, body, headers = {}) {
  const res = await fetch(API + p, {
    method,
    headers: { ...(token ? { Authorization: `Bearer ${token}` } : {}), ...(body ? { 'Content-Type': 'application/json' } : {}), ...headers },
    body: body ? JSON.stringify(body) : undefined,
  });
  const text = await res.text();
  let json = null;
  try { json = text ? JSON.parse(text) : null; } catch { json = null; }
  return { status: res.status, headers: res.headers, text, json };
}

async function shot(page, name) {
  const file = path.join(OUT, `${name}.png`);
  await page.screenshot({ path: file, fullPage: true });
  log(`screenshot ${file}`);
}

// Not 'networkidle': the app's start-up GET /api/v1/health never reads its body, so Chromium keeps it pending.
async function settle(page) {
  await page.waitForLoadState('load', { timeout: 20000 }).catch(() => {});
  await page.waitForTimeout(1500);
}

async function poll(fn, { timeoutMs = 90000, intervalMs = 2000 } = {}) {
  const end = Date.now() + timeoutMs;
  let last;
  while (Date.now() < end) {
    last = await fn();
    if (last) return last;
    await new Promise((r) => setTimeout(r, intervalMs));
  }
  return last;
}

/** A browser session of one Keycloak user: context + page + the latest access token seen on the token endpoint. */
async function session(browser, who, { viewport = VIEWPORT, storageState } = {}) {
  const context = await browser.newContext({ viewport, deviceScaleFactor: 1, storageState });
  const s = { who, context, token: null, page: null };
  context.on('response', async (r) => {
    try {
      if (r.url().includes('/protocol/openid-connect/token') && r.status() === 200) {
        s.token = (await r.json()).access_token;
      }
      if (r.url().startsWith(API) && r.status() >= 500) {
        serverErrors.push(`${who} ${r.request().method()} ${r.url()} -> ${r.status()}`);
      }
    } catch { /* body not available (redirects) */ }
  });
  // External pages are stubbed: no traffic leaves the machine (BitLabs iframe, offer tracking redirects).
  await context.route(/^https:\/\/(web\.bitlabs\.ai|tracker\.example\.com)\//, (route) =>
    route.fulfill({ status: 200, contentType: 'text/html', body: '<html><body>stub</body></html>' }));
  s.page = await context.newPage();
  return s;
}

async function keycloakLogin(page, who) {
  await page.waitForURL(/\/realms\/lottery\/protocol\/openid-connect\/auth|\/login-actions\//, { timeout: 20000 });
  await page.fill('#username', env[`SMOKE_${who}_USERNAME`]).catch(() => {}); // prompt=login may pre-fill / hide it
  await page.fill('#password', env[`SMOKE_${who}_PASSWORD`]);
  await page.click('#kc-login');
  await page.waitForURL((u) => u.toString().startsWith(FE), { timeout: 20000 });
}

async function login(s, { shots = false } = {}) {
  const { page } = s;
  await page.goto(FE + '/');
  await settle(page);
  if (shots) await shot(page, '01-welcome');
  await page.getByRole('button', { name: /get started/i }).click();
  await page.waitForURL(/\/realms\/lottery\//, { timeout: 20000 });
  if (shots) {
    await settle(page);
    await shot(page, '02-keycloak-login');
  }
  await keycloakLogin(page, s.who);
  await poll(async () => s.token, { timeoutMs: 10000, intervalMs: 200 });
  await settle(page);
  return s.token;
}

async function goto(s, route) {
  await s.page.goto(FE + route);
  await settle(s.page);
}

async function textOf(page) {
  return page.locator('body').innerText();
}

async function noHorizontalScroll(page) {
  return page.evaluate(() => document.documentElement.scrollWidth <= window.innerWidth + 1);
}

/** The body background is sized to the root element: a root shorter than the page tiles it with a visible seam. */
async function backgroundCoversPage(page) {
  return page.evaluate(() => document.documentElement.getBoundingClientRect().height + 1 >= document.documentElement.scrollHeight);
}

function dialog(page) {
  return page.getByRole('dialog');
}

/**
 * Innermost element that contains the given text and the given button (an offer or reward card). Requiring the
 * card's own button keeps "My redemptions" rows (same title, other buttons such as Copy) from matching on a re-run.
 */
function cardOf(page, text, button) {
  return page.locator(':is(article, li, section, div)')
    .filter({ hasText: text, has: page.getByRole('button', { name: button }) }).last();
}

async function main() {
  log(`FE ${FE}  API ${API}  public base ${PUBLIC_BASE}  out ${OUT}`);
  for (const k of ['SMOKE_USER_USERNAME', 'SMOKE_USER_PASSWORD', 'SMOKE_ADMIN_USERNAME', 'SMOKE_ADMIN_PASSWORD',
    'SMOKE_ADMIN2_USERNAME', 'SMOKE_ADMIN2_PASSWORD', 'BITLABS_APP_SECRET']) {
    if (!env[k]) throw new Error(`${k} is not set (see scripts/smoke/README.md)`);
  }
  const browser = await chromium.launch();
  const ctx = {};
  try {
    await step('preflight', async () => {
      const health = await api(null, 'GET', '/actuator/health');
      check('actuator health is UP', health.status === 200 && health.json?.status === 'UP', health.text);
      const v1 = await api(null, 'GET', '/api/v1/health');
      check('/api/v1/health is UP', v1.status === 200, v1.text.slice(0, 80));
      const ui = await api(null, 'GET', '/swagger-ui/index.html');
      const docs = await api(null, 'GET', '/v3/api-docs');
      check('Swagger UI and OpenAPI docs are off by default (404)', ui.status === 404 && docs.status === 404,
        `swagger-ui ${ui.status}, api-docs ${docs.status}`);
      const anon = await api(null, 'GET', '/api/v1/points/balance');
      check('anonymous API call is 401 with ErrorResponse JSON', anon.status === 401 && anon.json?.error === 'UNAUTHORIZED', anon.text.slice(0, 120));
      check('the 401 opens no server session (no Set-Cookie)', !anon.headers.get('set-cookie'),
        anon.headers.get('set-cookie') ? 'Set-Cookie present' : '');
    });

    // ---------------------------------------------------------------- normal user: login, token, dashboard
    const user = await session(browser, 'USER');
    ctx.user = user;
    await step('user login through the Keycloak login page', async () => {
      const token = await login(user, { shots: true });
      check('user got an access token', !!token);
      const c = claims(token);
      ctx.userId = c.sub;
      const aud = Array.isArray(c.aud) ? c.aud : [c.aud];
      check('access token aud contains lottery-backend', aud.includes('lottery-backend'), JSON.stringify(c.aud));
      check('access token carries auth_time', Number.isInteger(c.auth_time), String(c.auth_time));
      check('access token azp is lottery-frontend', c.azp === 'lottery-frontend', c.azp);
      check('user token has no ADMIN role', !(c.realm_access?.roles || []).includes('ADMIN'));
    });

    await step('dashboard', async () => {
      await goto(user, '/');
      const body = await textOf(user.page);
      await shot(user.page, '03-dashboard');
      check('dashboard renders the points overview', /points overview/i.test(body), body.slice(0, 80));
      check('dashboard shows no error banner (first login)', !/Something went wrong/i.test(body));
      const cta = await user.page.getByRole('link', { name: 'Browse offers' }).evaluate((el) => {
        const s = getComputedStyle(el);
        return { color: s.color, background: s.backgroundColor };
      });
      check('dashboard CTA "Browse offers" text is visible (text color differs from its background)',
        cta.color !== cta.background, JSON.stringify(cta));
    });

    await step('profile: set phone number (fresh login, no re-auth needed)', async () => {
      await goto(user, '/profile');
      await user.page.getByRole('button', { name: /edit/i }).first().click();
      const d = dialog(user.page);
      await d.locator('[name=phoneNumber]').fill(PHONE);
      await d.getByRole('button', { name: /save/i }).click();
      await d.waitFor({ state: 'hidden', timeout: 10000 }).catch(() => {});
      await settle(user.page);
      await shot(user.page, '04-profile-phone');
      const me = await api(user.token, 'GET', '/api/v1/users/me');
      check('profile phone saved (E.164)', me.json?.phoneNumber === PHONE, String(me.json?.phoneNumber));
    });

    await step('legacy money UI is hidden', async () => {
      const nav = await user.page.locator('nav').first().innerText();
      check('navbar has no Wallet / Lotteries / Competitions', !/wallet|lotteries|competitions/i.test(nav), nav.replace(/\s+/g, ' '));
      await goto(user, '/wallet');
      check('/wallet redirects to /points', new URL(user.page.url()).pathname === '/points', user.page.url());
      await goto(user, '/lotteries');
      check('/lotteries redirects to /offers', new URL(user.page.url()).pathname === '/offers', user.page.url());
      await goto(user, '/competitions');
      check('/competitions redirects to /offers', new URL(user.page.url()).pathname === '/offers', user.page.url());
    });

    await step('admin pages are forbidden for the normal user', async () => {
      await goto(user, '/admin/redemptions');
      check('UI: /admin/redemptions sends the normal user away', new URL(user.page.url()).pathname === '/', user.page.url());
      const nav = await user.page.locator('nav').first().innerText();
      check('UI: no Admin link in the navbar', !/\badmin\b/i.test(nav));
      for (const p of ['/api/v1/admin/redemptions', '/api/v1/admin/networks', '/api/v1/admin/conversions']) {
        const r = await api(user.token, 'GET', p);
        check(`API: ${p} is 403 FORBIDDEN JSON`, r.status === 403 && r.json?.error === 'FORBIDDEN', `${r.status} ${r.text.slice(0, 100)}`);
      }
    });

    // ---------------------------------------------------------------- admin: networks, offer, redemption option
    const admin = await session(browser, 'ADMIN');
    ctx.admin = admin;
    await step('admin login', async () => {
      const token = await login(admin);
      check('admin token has ADMIN role', (claims(token).realm_access?.roles || []).includes('ADMIN'));
      ctx.adminId = claims(token).sub;
    });

    await step('admin: allow the local postback source IPs on the BitLabs network (admin UI)', async () => {
      await goto(admin, '/admin/networks');
      await shot(admin.page, '05-admin-networks');
      const before = (await api(admin.token, 'GET', '/api/v1/admin/networks')).json.find((n) => n.code === 'bitlabs');
      const missing = ['127.0.0.1', '::1'].filter((ip) => !before.allowedIps.includes(ip));
      if (missing.length) {
        await admin.page.getByRole('button', { name: /edit bitlabs/i }).click();
        const d = dialog(admin.page);
        const area = d.locator('[name=allowedIps]');
        await area.fill([...before.allowedIps, ...missing].join('\n'));
        await d.getByRole('button', { name: /save/i }).click();
        await d.waitFor({ state: 'hidden', timeout: 10000 });
        await settle(admin.page);
      }
      const after = (await api(admin.token, 'GET', '/api/v1/admin/networks')).json.find((n) => n.code === 'bitlabs');
      check('BitLabs allowlist contains 127.0.0.1 and ::1', after.allowedIps.includes('127.0.0.1') && after.allowedIps.includes('::1'),
        after.allowedIps.join(','));
      check('BitLabs secret is configured', after.secretConfigured === true);
      check('BitLabs postback URL uses APP_PUBLIC_API_BASE_URL', after.postbackUrl === `${PUBLIC_BASE.replace(/\/$/, '')}/api/public/postback/bitlabs`,
        after.postbackUrl);
      ctx.bitlabsNetworkId = after.id;
    });

    await step('admin: GENERIC network for direct offers (admin UI)', async () => {
      let net = (await api(admin.token, 'GET', '/api/v1/admin/networks')).json.find((n) => n.secretRef === GENERIC_SECRET_REF);
      if (!net) {
        await goto(admin, '/admin/networks');
        await admin.page.getByRole('button', { name: /new network/i }).click();
        const d = dialog(admin.page);
        await d.locator('[name=code]').fill(GENERIC_SECRET_REF);
        await d.locator('[name=name]').fill('Smoke direct offers');
        await d.locator('[name=adapterType]').selectOption('GENERIC');
        await d.locator('[name=secretRef]').fill(GENERIC_SECRET_REF);
        await d.locator('[name=allowedIps]').fill('127.0.0.1\n::1');
        await d.locator('[name=maxPayoutPerConversion]').fill('50');
        await d.locator('[name=clickIdParam]').fill('click_id');
        await d.locator('[name=txnIdParam]').fill('txn_id');
        await d.locator('[name=payoutParam]').fill('payout');
        await d.locator('[name=statusParam]').fill('status');
        await d.locator('[name=approvedValues]').fill('approved');
        await d.locator('[name=reversedValues]').fill('reversed');
        await d.locator('[name=signatureParam]').fill('sig');
        await shot(admin.page, '06-admin-network-form');
        await d.getByRole('button', { name: /save/i }).click();
        await d.waitFor({ state: 'hidden', timeout: 10000 });
        await settle(admin.page);
        net = (await api(admin.token, 'GET', '/api/v1/admin/networks')).json.find((n) => n.secretRef === GENERIC_SECRET_REF);
      }
      check('GENERIC network exists and is active', net && net.active && net.adapterType === 'GENERIC', net && net.code);
      check('GENERIC network secret is configured (APP_NETWORKS_SECRETS_SMOKEGEN)', net && net.secretConfigured === true);
      ctx.genericNetwork = net;
    });

    await step('admin: offer (admin UI)', async () => {
      ctx.offerTitle = `Smoke offer ${RUN}`;
      await goto(admin, '/admin/offers');
      await admin.page.getByRole('button', { name: /new offer/i }).click();
      const d = dialog(admin.page);
      await d.locator('[name=networkId]').selectOption(ctx.genericNetwork.id);
      await d.locator('[name=externalId]').fill(`smoke-${RUN}`);
      await d.locator('[name=title]').fill(ctx.offerTitle);
      await d.locator('[name=trackingUrlTemplate]').fill('https://tracker.example.com/click?cid={click_id}');
      await d.locator('[name=payout]').fill('2.00');
      await d.locator('[name=rewardPoints]').fill('1000');
      await d.getByRole('button', { name: /save/i }).click();
      await d.waitFor({ state: 'hidden', timeout: 10000 });
      await settle(admin.page);
      await shot(admin.page, '07-admin-offers');
      const offers = (await api(admin.token, 'GET', '/api/v1/admin/offers?size=100')).json.content;
      ctx.offer = offers.find((o) => o.title === ctx.offerTitle);
      check('offer created through the admin UI', !!ctx.offer, ctx.offer && `maxRewardPoints=${ctx.offer.maxRewardPoints}`);
    });

    await step('admin: redemption option (admin UI)', async () => {
      ctx.optionCode = `SMOKE${RUN}`.toUpperCase().slice(0, 32);
      ctx.optionTitle = `Smoke gift card ${RUN}`;
      await goto(admin, '/admin/redemption-options');
      await admin.page.getByRole('button', { name: /new reward/i }).click();
      const d = dialog(admin.page);
      await d.locator('[name=code]').fill(ctx.optionCode);
      await d.locator('[name=title]').fill(ctx.optionTitle);
      await d.locator('[name=pointsCost]').fill('5000');
      await d.locator('[name=faceValue]').fill('5');
      await d.locator('[name=faceCurrency]').fill('USD');
      const active = d.locator('[name=active]');
      if (!(await active.isChecked())) await active.check();
      await d.getByRole('button', { name: /save/i }).click();
      await d.waitFor({ state: 'hidden', timeout: 10000 });
      await settle(admin.page);
      await shot(admin.page, '08-admin-redemption-options');
      const opts = (await api(user.token, 'GET', '/api/v1/redemption-options')).json;
      ctx.option = (opts || []).find((o) => o.code === ctx.optionCode || o.title === ctx.optionTitle);
      check('active redemption option visible to the user', !!ctx.option, JSON.stringify(ctx.option || opts).slice(0, 160));
    });

    // ---------------------------------------------------------------- user: offers, click, offerwall
    await step('user: offers list and click', async () => {
      await goto(user, '/offers');
      await shot(user.page, '09-offers');
      const card = cardOf(user.page, ctx.offerTitle, /start/i);
      check('offer is listed for the user', await card.count() > 0);
      const popupPromise = user.context.waitForEvent('page', { timeout: 15000 });
      await card.getByRole('button', { name: /start/i }).click();
      const popup = await popupPromise;
      await popup.waitForURL(/tracker\.example\.com/, { timeout: 15000 });
      const redirect = new URL(popup.url());
      const clickId = redirect.searchParams.get('cid');
      check('offer click opens the tracking URL with a click id', /^[0-9a-f-]{36}$/.test(clickId || ''), popup.url());
      await popup.close();
      const row = sql(`SELECT user_id || '|' || offer_id FROM lottery.clicks WHERE click_id = '${clickId}'`);
      check('click row recorded for this user and offer', row === `${ctx.userId}|${ctx.offer.id}`, row);
      ctx.clickId = clickId;
    });

    await step('user: offerwall iframe', async () => {
      await goto(user, '/offerwall');
      const src = await user.page.locator('iframe').first().getAttribute('src');
      await shot(user.page, '10-offerwall');
      const u = new URL(src);
      ctx.bitlabsUid = u.searchParams.get('uid');
      check('offerwall iframe points to web.bitlabs.ai with token and theme', u.host === 'web.bitlabs.ai' && !!u.searchParams.get('token')
        && u.searchParams.get('theme') === 'DARK', src.replace(/token=[^&]+/, 'token=***'));
      check('iframe uid is pseudonymous (22 base62 chars, not the user id)', /^[A-Za-z0-9]{22}$/.test(ctx.bitlabsUid || '')
        && !src.includes(ctx.userId), ctx.bitlabsUid);
      const dbUid = sql(`SELECT external_uid FROM lottery.offerwall_identities WHERE user_id = '${ctx.userId}' AND unlinked_at IS NULL`);
      check('iframe uid equals offerwall_identities.external_uid', dbUid === ctx.bitlabsUid, dbUid);
    });

    // ---------------------------------------------------------------- BitLabs S2S postbacks
    const secret = env.BITLABS_APP_SECRET;
    const postback = async (params) => {
      const url = buildSignedUrl({ base: PUBLIC_BASE, code: 'bitlabs', secret, params });
      const res = await send(url);
      log(`postback ${url.replace(/hash=[0-9a-f]+/, 'hash=…')} -> ${res.status} ${res.body}`);
      return res;
    };
    /** What a base reward becomes for the user right now: the level and streak bonus is added, rounded down. */
    const withBonus = async (basePoints) => {
      const summary = (await api(user.token, 'GET', '/api/v1/gamification/me')).json;
      return basePoints + Math.floor((basePoints * Math.round(summary.totalBonusRate * 10000)) / 10000);
    };
    ctx.tx1 = `smk${RUN}a`;
    ctx.tx2 = `smk${RUN}b`;

    // ---------------------------------------------------------------- levels and streaks
    await step('user: daily check-in from the dashboard', async () => {
      const before = (await api(user.token, 'GET', '/api/v1/gamification/me')).json;
      await goto(user, '/');
      if (!before.streak.checkedInToday) {
        await user.page.getByRole('button', { name: 'Check in' }).click();
        await settle(user.page);
      }
      await shot(user.page, '10a-dashboard-checked-in');
      check('dashboard shows that the user checked in today', (await textOf(user.page)).includes('Checked in today'));
      const again = await api(user.token, 'POST', '/api/v1/gamification/check-in');
      const expected = before.streak.checkedInToday ? before.streak.current : before.streak.current + 1;
      check('a second check-in the same day changes nothing', again.status === 200 && again.json?.streak.current === expected
        && again.json?.streak.checkedInToday === true, `${again.status} ${JSON.stringify(again.json?.streak)}`);
    });

    await step('postback: credit, duplicate, second credit', async () => {
      ctx.b0 = (await api(user.token, 'GET', '/api/v1/points/balance')).json;
      log(`balance before the postbacks: ${JSON.stringify(ctx.b0)}`);
      const bad = await send(buildSignedUrl({ base: PUBLIC_BASE, code: 'bitlabs', secret: 'wrong-secret',
        params: { uid: ctx.bitlabsUid, tx: `${ctx.tx1}x`, type: 'COMPLETE', usd: '1.00', state: 'COMPLETED' } }));
      check('postback with a wrong signature is 403', bad.status === 403, `${bad.status} ${bad.body}`);
      ctx.reward1 = await withBonus(7000);
      const p = { uid: ctx.bitlabsUid, tx: ctx.tx1, type: 'COMPLETE', usd: '10.00', val: '7000', state: 'COMPLETED', offer_id: 'smoke' };
      const r1 = await postback(p);
      check('credit postback answered 200 OK', r1.status === 200 && r1.body === 'OK', `${r1.status} ${r1.body}`);
      const r2 = await postback(p);
      check('duplicate postback answered 200 OK', r2.status === 200 && r2.body === 'OK', `${r2.status} ${r2.body}`);
      const conv = sql(`SELECT count(*) || '|' || max(reward_points) || '|' || max(status) FROM lottery.conversions WHERE external_txn_id = '${ctx.tx1}'`);
      check(`exactly one conversion, ${ctx.reward1} points, PENDING (credited once)`, conv === `1|${ctx.reward1}|PENDING`, conv);
      const events = sql(`SELECT string_agg(processing_status, ',' ORDER BY received_at) FROM lottery.postback_events WHERE raw_query LIKE '%tx=${ctx.tx1}&%'`);
      check('postback_events: APPLIED then DUPLICATE', events === 'APPLIED,DUPLICATE', events);
      const ledger = sql(`SELECT count(*) FROM lottery.points_transactions WHERE idempotency_key LIKE 'conv:' || (SELECT id FROM lottery.conversions WHERE external_txn_id = '${ctx.tx1}') || ':%'`);
      check('one ledger transaction for the credit', ledger === '1', ledger);
      const level = (await api(user.token, 'GET', '/api/v1/gamification/me')).json?.level.current;
      check('the first credit lifts the user to Silver or higher', level === 'SILVER' || level === 'GOLD', level);
      ctx.reward2 = await withBonus(1400);
      check('the second credit gets a bonus', ctx.reward2 > 1400, `${ctx.reward2}`);
      ctx.rewards = ctx.reward1 + ctx.reward2;
      const r3 = await postback({ uid: ctx.bitlabsUid, tx: ctx.tx2, type: 'COMPLETE', usd: '2.00', val: '1400', state: 'COMPLETED' });
      check('second credit postback answered 200 OK', r3.status === 200, `${r3.status} ${r3.body}`);
      const bal = (await api(user.token, 'GET', '/api/v1/points/balance')).json;
      check(`balance: +${ctx.rewards} pending, available unchanged`, bal?.pending === ctx.b0.pending + ctx.rewards && bal?.available === ctx.b0.available,
        JSON.stringify(bal));
    });

    await step('user: points page shows PENDING', async () => {
      await goto(user, '/points');
      await shot(user.page, '11-points-pending');
      const body = await textOf(user.page);
      const pending = (ctx.b0.pending + ctx.rewards).toLocaleString('en-US');
      check('points page shows the pending conversions', /Pending/.test(body) && body.includes(pending), body.slice(0, 200).replace(/\s+/g, ' '));
    });

    await step('hold release job makes the points AVAILABLE', async () => {
      sql(`UPDATE lottery.conversions SET hold_until = now() - interval '1 minute' WHERE user_id = '${ctx.userId}' AND status = 'PENDING'`);
      log('hold_until moved into the past (local DB only); waiting for the conversionHoldRelease job');
      ctx.available = ctx.b0.available + ctx.b0.pending + ctx.rewards;
      const bal = await poll(async () => {
        const b = (await api(user.token, 'GET', '/api/v1/points/balance')).json;
        return b && b.available === ctx.available && b.pending === 0 ? b : null;
      }, { timeoutMs: 150000, intervalMs: 3000 });
      check(`balance: ${ctx.available} available, 0 pending after the hold release`, !!bal, JSON.stringify(bal));
      const st = sql(`SELECT string_agg(DISTINCT status, ',') FROM lottery.conversions WHERE external_txn_id IN ('${ctx.tx1}','${ctx.tx2}')`);
      check('both conversions APPROVED', st === 'APPROVED', st);
      await goto(user, '/points');
      await shot(user.page, '12-points-available');
    });

    // ---------------------------------------------------------------- phone override, eligibility
    await step('admin: audited phone verification override (SMS not used)', async () => {
      const self = await api(admin.token, 'PUT', `/api/v1/admin/users/${ctx.adminId}/phone-verification`, { verified: true, reason: 'smoke self' });
      check('admin cannot override their own phone (403 SELF_ACTION_FORBIDDEN)', self.status === 403 && self.json?.error === 'SELF_ACTION_FORBIDDEN',
        `${self.status} ${self.text.slice(0, 100)}`);
      const r = await api(admin.token, 'PUT', `/api/v1/admin/users/${ctx.userId}/phone-verification`,
        { verified: true, reason: `smoke ${RUN}: verified by a support call` });
      check('phone override answered 200 phoneVerified=true', r.status === 200 && r.json?.phoneVerified === true, `${r.status} ${r.text.slice(0, 160)}`);
      const audit = await api(admin.token, 'GET', `/api/v1/admin/audit-log?entityType=USER&size=20`);
      const entry = (audit.json?.content || []).find((e) => e.entityId === ctx.userId && e.action === 'PHONE_VERIFICATION_OVERRIDE');
      check('audit log has PHONE_VERIFICATION_OVERRIDE with the admin as actor', entry && entry.actorId === ctx.adminId,
        JSON.stringify(entry || audit.json).slice(0, 200));
    });

    await step('eligibility (account age and matured credit moved back 46 days in the local DB)', async () => {
      sql(`UPDATE lottery.users SET created_at = created_at - interval '46 days' WHERE id = '${ctx.userId}'`);
      sql(`UPDATE lottery.conversions SET created_at = created_at - interval '46 days' WHERE user_id = '${ctx.userId}'`);
      const el = (await api(user.token, 'GET', '/api/v1/redemptions/eligibility')).json;
      check('user is eligible to redeem', el?.eligible === true, JSON.stringify(el));
    });

    // ---------------------------------------------------------------- redeem, idempotent retry, cancel, approve
    const redeemInUi = async (shotName, reauths = 0) => {
      await goto(user, '/redeem');
      let captured = null;
      const onReq = (req) => {
        if (req.method() === 'POST' && req.url() === `${API}/api/v1/redemptions`) {
          captured = { key: req.headers()['x-idempotency-key'], body: req.postData() };
        }
      };
      user.page.on('request', onReq);
      try {
        const card = cardOf(user.page, ctx.optionTitle, /^redeem$/i);
        await card.waitFor({ timeout: 15000 });
        await card.getByRole('button', { name: /^redeem$/i }).click();
        const d = dialog(user.page);
        await d.getByRole('button', { name: /confirm|redeem/i }).last().click();
        await settle(user.page);
        if (await user.page.getByText(/sign in again/i).count()) {
          if (reauths >= MAX_REAUTH) {
            throw new Error(`re-auth still requested after ${reauths} sign-in(s)`);
          }
          log('re-auth requested (auth_time older than 5 minutes): signing in again');
          await user.page.getByRole('button', { name: /sign in again/i }).first().click();
          await keycloakLogin(user.page, 'USER');
          await settle(user.page);
        } else {
          await shot(user.page, shotName);
          return captured;
        }
      } finally {
        // Also on an exception and before a retry, so no stale listener keeps capturing later requests
        user.page.off('request', onReq);
      }
      return redeemInUi(shotName, reauths + 1);
    };

    await step('redeem with an idempotency key, then retry with the same key', async () => {
      const req = await redeemInUi('13-redeem-submitted');
      check('POST /redemptions carried X-Idempotency-Key', !!req?.key, req?.key);
      const mine = (await api(user.token, 'GET', '/api/v1/redemptions')).json?.content || [];
      const first = mine.find((r) => r.status === 'PENDING');
      check('one PENDING redemption created', !!first, JSON.stringify(mine).slice(0, 200));
      ctx.redemption1 = first;
      const replay = await api(user.token, 'POST', '/api/v1/redemptions', JSON.parse(req.body), { 'X-Idempotency-Key': req.key });
      check('retry with the same key replays the same redemption', [200, 201].includes(replay.status) && replay.json?.id === first?.id,
        `${replay.status} ${replay.text.slice(0, 160)}`);
      check('replay is marked X-Idempotent-Replayed: true', replay.headers.get('x-idempotent-replayed') === 'true',
        String(replay.headers.get('x-idempotent-replayed')));
      const count = sql(`SELECT count(*) FROM lottery.redemption_requests WHERE user_id = '${ctx.userId}' AND status = 'PENDING'`);
      check('still exactly one PENDING redemption in the DB', count === '1', count);
      const other = await api(user.token, 'POST', '/api/v1/redemptions', { optionId: '00000000-0000-4000-8000-000000000000' }, { 'X-Idempotency-Key': req.key });
      check('same key with a different body is rejected (422/409)', [409, 422].includes(other.status), `${other.status} ${other.text.slice(0, 120)}`);
      const bal = (await api(user.token, 'GET', '/api/v1/points/balance')).json;
      check('5000 points reserved', bal?.reserved === 5000 && bal?.available === ctx.available - 5000, JSON.stringify(bal));
    });

    await step('user cancels the redemption', async () => {
      await goto(user, '/redeem');
      const cancelButton = user.page.getByRole('button', { name: /cancel request/i }).first();
      const border = await cancelButton.evaluate((el) => `${getComputedStyle(el).borderTopWidth} ${getComputedStyle(el).borderTopStyle}`);
      check('"Cancel request" button keeps its Tailwind border', border === '1px solid', border);
      await cancelButton.click();
      const d = dialog(user.page);
      await d.getByRole('button', { name: /confirm|cancel request|yes/i }).last().click();
      await d.waitFor({ state: 'hidden', timeout: 10000 }).catch(() => {});
      await settle(user.page);
      await shot(user.page, '14-redeem-cancelled');
      const st = sql(`SELECT status FROM lottery.redemption_requests WHERE id = '${ctx.redemption1?.id}'`);
      check('redemption is CANCELLED', st === 'CANCELLED', st);
      const bal = (await api(user.token, 'GET', '/api/v1/points/balance')).json;
      check('points returned to available, 0 reserved', bal?.available === ctx.available && bal?.reserved === 0, JSON.stringify(bal));
    });

    await step('user creates another redemption', async () => {
      await redeemInUi('15-redeem-second');
      const mine = (await api(user.token, 'GET', '/api/v1/redemptions')).json?.content || [];
      ctx.redemption2 = mine.find((r) => r.status === 'PENDING');
      check('second PENDING redemption created', !!ctx.redemption2 && ctx.redemption2.id !== ctx.redemption1?.id);
    });

    const admin2 = await session(browser, 'ADMIN2');
    await step('second admin approves it in the admin UI', async () => {
      await login(admin2);
      await goto(admin2, '/admin/redemptions');
      await shot(admin2.page, '16-admin-redemptions');
      await admin2.page.getByRole('button', { name: /^approve$/i }).first().click();
      const d = dialog(admin2.page);
      await d.locator('[name=voucherCode]').fill(`SMOKE-VOUCHER-${RUN}`);
      await d.locator('[name=adminNote]').fill('smoke approval');
      await d.getByRole('button', { name: /approve/i }).last().click();
      await d.waitFor({ state: 'hidden', timeout: 10000 });
      await settle(admin2.page);
      await shot(admin2.page, '17-admin-redemption-approved');
      const row = sql(`SELECT status || '|' || decided_by FROM lottery.redemption_requests WHERE id = '${ctx.redemption2?.id}'`);
      check('redemption APPROVED by the second admin', row === `APPROVED|${claims(admin2.token).sub}`, row);
      const bal = (await api(user.token, 'GET', '/api/v1/points/balance')).json;
      check('balance after approval: 5000 spent, 0 reserved', bal?.available === ctx.available - 5000 && bal?.reserved === 0, JSON.stringify(bal));
      await goto(user, '/redeem');
      await shot(user.page, '18-user-redemption-completed');
      check('user sees the voucher code', (await textOf(user.page)).includes(`SMOKE-VOUCHER-${RUN}`));
    });

    // ---------------------------------------------------------------- reversal
    await step('reversal postback (BitLabs RECONCILIATION) and its effect', async () => {
      const before = (await api(user.token, 'GET', '/api/v1/points/balance')).json;
      const r = await postback({ uid: ctx.bitlabsUid, tx: `r${ctx.tx2}`, ref: ctx.tx2, type: 'RECONCILIATION', usd: '-2.00', val: '-1400', state: 'COMPLETED' });
      check('reversal postback answered 200 OK', r.status === 200 && r.body === 'OK', `${r.status} ${r.body}`);
      const st = sql(`SELECT status FROM lottery.conversions WHERE external_txn_id = '${ctx.tx2}'`);
      check('conversion REVERSED', st === 'REVERSED', st);
      const bal = (await api(user.token, 'GET', '/api/v1/points/balance')).json;
      check(`${ctx.reward2} points (bonus included) clawed back from available, no debt`, bal?.available === before.available - ctx.reward2 && bal?.debt === 0,
        `${JSON.stringify(before)} -> ${JSON.stringify(bal)}`);
      const again = await postback({ uid: ctx.bitlabsUid, tx: `r${ctx.tx2}`, ref: ctx.tx2, type: 'RECONCILIATION', usd: '-2.00', val: '-1400', state: 'COMPLETED' });
      const bal2 = (await api(user.token, 'GET', '/api/v1/points/balance')).json;
      check('duplicate reversal is a no-op', again.status === 200 && bal2?.available === before.available - ctx.reward2, JSON.stringify(bal2));
      await goto(user, '/points');
      await shot(user.page, '19-points-after-reversal');
      await goto(admin, '/admin/conversions');
      await admin.page.getByLabel('Show').selectOption({ label: 'All' });
      await settle(admin.page);
      await shot(admin.page, '20-admin-conversions');
      check('admin conversions list shows the reversed conversion', (await textOf(admin.page)).includes('Reversed'));
      const pb = await api(admin.token, 'GET', '/api/v1/admin/postbacks?size=50');
      check('admin postbacks list loads', pb.status === 200 && (pb.json?.content || []).length > 0, `${pb.status}`);
    });

    // ---------------------------------------------------------------- i18n, mobile
    await step('i18n switch', async () => {
      await goto(user, '/points');
      await user.page.locator('header .dropbtn').first().click();
      await user.page.getByRole('button', { name: /UA \(Українська\)/ }).click();
      await settle(user.page);
      const nav = await user.page.locator('nav').first().innerText();
      await shot(user.page, '21-i18n-ua');
      check('navbar switches to Ukrainian', /Бали/.test(nav) && /Пропозиції/.test(nav), nav.replace(/\s+/g, ' '));
      await user.page.locator('header .dropbtn').first().click();
      await user.page.getByRole('button', { name: /EN \(English\)/ }).click();
      await settle(user.page);
      check('navbar switches back to English', /Points/.test(await user.page.locator('nav').first().innerText()));
    });

    await step('mobile viewport', async () => {
      const state = await user.context.storageState();
      const mobile = await session(browser, 'USER', { viewport: MOBILE, storageState: state });
      for (const [route, name] of [['/', '22-mobile-dashboard'], ['/offers', '23-mobile-offers'], ['/points', '24-mobile-points'],
        ['/redeem', '25-mobile-redeem'], ['/offerwall', '26-mobile-offerwall']]) {
        await goto(mobile, route);
        if (/\/realms\//.test(mobile.page.url())) await keycloakLogin(mobile.page, 'USER');
        await settle(mobile.page);
        await shot(mobile.page, name);
        check(`mobile ${route} has no horizontal scroll`, await noHorizontalScroll(mobile.page));
        if (route === '/') {
          check('mobile dashboard background covers the whole page (no tiled seam)', await backgroundCoversPage(mobile.page));
        }
      }
      await mobile.context.close();
    });

    await step('no 5xx responses from the API during the UI run', async () => {
      check('no API 5xx seen by the browser', serverErrors.length === 0, serverErrors.join('; '));
    });
  } finally {
    await browser.close();
  }
  const failed = results.filter((r) => !r.ok);
  log(`=== ${results.length - failed.length}/${results.length} checks passed`);
  failed.forEach((f) => log(`FAILED: ${f.name}${f.detail ? ' :: ' + f.detail : ''}`));
  return failed.length === 0 ? 0 : 1;
}

main().then((code) => process.exit(code), (err) => { log(`ABORT ${err.stack || err}`); process.exit(2); });
