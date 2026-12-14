// sso-node: Keycloak SSO test app (Express + openid-client v6).
// Start with ../../run-node.sh (loads apps.env and .env, sets NODE_EXTRA_CA_CERTS).
import express from 'express';
import session from 'express-session';
import * as oidc from 'openid-client';
import * as jose from 'jose';
import { page, esc, userCard, ssoCard, claimsTable } from './views.js';

const ISSUER = process.env.KC_ISSUER;
const CLIENT_ID = process.env.KC_CLIENT_ID || 'sso-node';
const SECRET = process.env.KC_CLIENT_SECRET;
const APP = process.env.NODE_URL;               // e.g. http://192.168.1.167:3001
const PORT = Number(new URL(APP).port || 3001);
const ADMIN_GROUP = 'KC-Admins';
for (const [k, v] of Object.entries({ KC_ISSUER: ISSUER, KC_CLIENT_SECRET: SECRET, NODE_URL: APP, SESSION_SECRET: process.env.SESSION_SECRET }))
  if (!v) { console.error(`Missing environment variable ${k}`); process.exit(1); }

// Discover Keycloak lazily so the app starts (and shows a clear error) even if Keycloak is unreachable.
let config, jwks;
async function kc() {
  if (!config) {
    config = await oidc.discovery(new URL(ISSUER), CLIENT_ID, SECRET);
    jwks = jose.createRemoteJWKSet(new URL(config.serverMetadata().jwks_uri));
  }
  return config;
}

const store = new session.MemoryStore();
const sessionsBySid = new Map();                // Keycloak sid -> Set of local session ids (for back-channel logout)

const app = express();
app.use(session({
  name: 'sso_node_session',                     // cookies are shared across ports on one host: keep names unique
  secret: process.env.SESSION_SECRET, store, resave: false, saveUninitialized: false,
  cookie: { httpOnly: true, sameSite: 'lax', maxAge: 8 * 3600 * 1000 },
}));

const render = (req, res, title, body, status = 200) =>
  res.status(status).send(page({ app: 'Node.js', title, user: req.session.user, body }));

app.get('/', (req, res) => {
  const u = req.session.user;
  if (!u) return render(req, res, 'Home', `
    <div class="card"><h2>You are not logged in</h2>
      <p>Click <b>Log in</b> to sign in with your AD account through Keycloak.
      If you already signed in to one of the other apps in this browser, you will come straight back
      without a password prompt. That's SSO.</p>
      <a class="btn" href="/login">Log in</a></div>`);
  render(req, res, 'Home', userCard(u) + ssoCard(u));
});

app.get('/admin', (req, res) => {
  const u = req.session.user;
  if (!u) return res.redirect('/login');
  if (!u.groups.includes(ADMIN_GROUP)) return render(req, res, 'Forbidden', `
    <div class="card bad"><h2>403 Forbidden</h2>
      <p>You are signed in as <b>${esc(u.username)}</b>, but the admin page needs group <b>${ADMIN_GROUP}</b>.</p>
      <p>Your groups: ${u.groups.length ? u.groups.map(esc).join(', ') : '<i>none</i>'}</p></div>`, 403);
  render(req, res, 'Admin', `
    <div class="card good"><h2>Admin area</h2>
      <p>Access granted: <b>${esc(u.username)}</b> is a member of <b>${ADMIN_GROUP}</b>.</p></div>
    <div class="card"><h2>All ID token claims</h2>${claimsTable(u.claims)}</div>`);
});

app.get('/login', async (req, res, next) => {
  try {
    const cfg = await kc();
    const code_verifier = oidc.randomPKCECodeVerifier();
    const state = oidc.randomState();
    const nonce = oidc.randomNonce();
    req.session.oidc = { code_verifier, state, nonce };
    const url = oidc.buildAuthorizationUrl(cfg, {
      redirect_uri: `${APP}/callback`, scope: 'openid profile email', state, nonce,
      code_challenge: await oidc.calculatePKCECodeChallenge(code_verifier), code_challenge_method: 'S256',
    });
    req.session.save(() => res.redirect(url.href));
  } catch (e) { next(e); }
});

app.get('/callback', async (req, res, next) => {
  try {
    if (req.query.error) throw new Error(`Keycloak returned ${req.query.error}: ${req.query.error_description ?? ''}`);
    const { code_verifier, state, nonce } = req.session.oidc ?? {};
    if (!state) throw new Error('No login in progress in this session (cookie lost or callback reloaded). Start again from Log in.');
    const tokens = await oidc.authorizationCodeGrant(await kc(), new URL(req.originalUrl, APP),
      { pkceCodeVerifier: code_verifier, expectedState: state, expectedNonce: nonce });   // verifies the ID token
    const c = tokens.claims();
    req.session.regenerate(err => {             // new session id after login (session fixation)
      if (err) return next(err);
      req.session.user = {
        sub: c.sub, username: c.preferred_username, name: [c.given_name, c.family_name].filter(Boolean).join(' '),
        email: c.email, groups: c.groups ?? [], sid: c.sid, authTime: c.auth_time, iat: c.iat,
        appLoginAt: Math.floor(Date.now() / 1000), claims: c,
      };
      req.session.idToken = tokens.id_token;
      if (c.sid) {
        if (!sessionsBySid.has(c.sid)) sessionsBySid.set(c.sid, new Set());
        sessionsBySid.get(c.sid).add(req.sessionID);
      }
      req.session.save(() => res.redirect('/'));
    });
  } catch (e) { next(e); }
});

app.get('/logout', (req, res) => res.redirect('/'));
// POST (not GET) so another site can't log you out with a link; the SameSite=Lax cookie isn't sent on cross-site POSTs.
app.post('/logout', async (req, res, next) => {
  try {
    const idToken = req.session.idToken;
    const sid = req.session.user?.sid;
    const url = oidc.buildEndSessionUrl(await kc(), {
      ...(idToken ? { id_token_hint: idToken } : {}), post_logout_redirect_uri: `${APP}/`,
    });
    sessionsBySid.get(sid)?.delete(req.sessionID);
    req.session.destroy(() => res.clearCookie('sso_node_session').redirect(url.href));
  } catch (e) { next(e); }
});

// Keycloak calls this server-to-server when the SSO session ends (logout in another app, admin, expiry).
app.post('/backchannel-logout', express.urlencoded({ extended: false }), async (req, res) => {
  try {
    await kc();
    const { payload } = await jose.jwtVerify(req.body.logout_token ?? '', jwks,
      { issuer: ISSUER, audience: CLIENT_ID, algorithms: ['RS256'], maxTokenAge: '2m' });
    if (!payload.events?.['http://schemas.openid.net/event/backchannel-logout'] || payload.nonce || !payload.sid)
      throw new Error('not a valid logout token');
    const ids = sessionsBySid.get(payload.sid) ?? new Set();
    for (const id of ids) store.destroy(id, () => {});
    sessionsBySid.delete(payload.sid);
    console.log(`back-channel logout: sid=${payload.sid} sub=${payload.sub} -> ${ids.size} local session(s) ended`);
    res.set('Cache-Control', 'no-store').sendStatus(200);
  } catch (e) {
    console.warn('back-channel logout rejected:', e.message);
    res.status(400).send('invalid logout_token');
  }
});

app.use((err, req, res, _next) => {
  console.error(err);
  render(req, res, 'Error', `<div class="card bad"><h2>Login error</h2><pre>${esc(err.message)}</pre>
    ${err.cause ? `<pre>${esc(String(err.cause.message ?? err.cause))}</pre>` : ''}
    <a class="btn" href="/">Back to home</a></div>`, 500);
});

app.listen(PORT, () => console.log(`sso-node listening on ${APP} (issuer ${ISSUER})`));
