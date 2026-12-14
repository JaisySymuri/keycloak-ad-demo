// HTML for the Node app. The Java and PHP apps render the same layout, so the three look alike.
export const esc = s => String(s ?? '').replace(/[&<>"']/g, ch => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[ch]));

const utc = t => t ? new Date(t * 1000).toISOString().replace('T', ' ').replace(/\.\d+Z$/, ' UTC') : '';
const APPS = [['Node.js', process.env.NODE_URL], ['Java', process.env.JAVA_URL], ['PHP', process.env.PHP_URL]];
const COLOR = { 'Node.js': '#3c873a', Java: '#e76f00', PHP: '#777bb4' };
const ago = s => s < 120 ? `${s} s` : `${Math.round(s / 60)} min`;
const SSO_GAP = 15;   // seconds between password entry and token issue above which the login counts as SSO

const CSS = `
*{box-sizing:border-box}body{margin:0;font:15px/1.5 system-ui,-apple-system,Segoe UI,Roboto,sans-serif;background:#f4f5f7;color:#1d2330}
header{display:flex;align-items:center;gap:18px;padding:12px 24px;background:#fff;border-bottom:4px solid var(--c)}
.badge{background:var(--c);color:#fff;font-weight:700;padding:4px 10px;border-radius:6px}
nav{display:flex;gap:14px;flex:1}nav a{color:#1d2330;text-decoration:none}nav a:hover{text-decoration:underline}
.apps{display:flex;gap:8px;align-items:center;color:#667}.apps a{padding:2px 8px;border:1px solid #ccd;border-radius:12px;text-decoration:none;color:#1d2330}
.apps a.me{background:#1d2330;color:#fff;border-color:#1d2330}
main{max-width:860px;margin:24px auto;padding:0 16px}
.card{background:#fff;border:1px solid #dde;border-radius:10px;padding:16px 22px;margin-bottom:18px}
.card h2{margin:0 0 10px;font-size:18px}.good{border-left:6px solid #2e9e5b}.bad{border-left:6px solid #c9372c}.info{border-left:6px solid #2f6fdb}
table{border-collapse:collapse;width:100%}td,th{text-align:left;padding:5px 8px;border-bottom:1px solid #eef;vertical-align:top}th{width:34%;color:#556;font-weight:600}
code,pre{font:13px ui-monospace,Menlo,Consolas,monospace;word-break:break-all;white-space:pre-wrap}
.tag{display:inline-block;background:#eef1f8;border-radius:10px;padding:0 8px;margin-right:4px}
.btn,button{display:inline-block;background:var(--c);color:#fff;border:0;border-radius:6px;padding:7px 16px;font:inherit;cursor:pointer;text-decoration:none}
.who{color:#556}form{margin:0}`;

export function page({ app, title, user, body }) {
  return `<!DOCTYPE html><html lang="en"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<title>${esc(title)} · SSO test · ${app}</title><style>:root{--c:${COLOR[app]}}${CSS}</style></head><body>
<header><span class="badge">${app} app</span>
<nav><a href="/">Home</a><a href="/admin">Admin</a></nav>
<span class="apps">Apps: ${APPS.map(([n, u]) => `<a class="${n === app ? 'me' : ''}" href="${esc(u)}/">${n}</a>`).join('')}</span>
${user ? `<span class="who">${esc(user.username)}</span><form method="post" action="/logout"><button>Log out</button></form>`
       : `<a class="btn" href="/login">Log in</a>`}
</header><main>${body}</main></body></html>`;
}

export const userCard = u => `<div class="card"><h2>Signed in as ${esc(u.username)}</h2><table>
<tr><th>Username</th><td>${esc(u.username)}</td></tr>
<tr><th>Name</th><td>${esc(u.name)}</td></tr>
<tr><th>Email</th><td>${esc(u.email)}</td></tr>
<tr><th>Groups</th><td>${u.groups.length ? u.groups.map(g => `<span class="tag">${esc(g)}</span>`).join('') : '<i>none</i>'}</td></tr>
<tr><th>User id (sub)</th><td><code>${esc(u.sub)}</code></td></tr></table></div>`;

export function ssoCard(u) {
  const sso = u.authTime && u.iat - u.authTime > SSO_GAP;
  return `<div class="card ${sso ? 'good' : 'info'}"><h2>${sso
      ? '✔ Signed in by SSO: no password was asked for this app'
      : 'You entered your password for this login'}</h2>
<p>${sso
      ? `Keycloak already had a session for you (password entered ${ago(u.iat - u.authTime)} before this app's login), so it sent you straight back.`
      : 'This app started the Keycloak session. Now open the other apps above: they should log you in without a password prompt.'}</p>
<table>
<tr><th>Keycloak session id (sid)</th><td><code>${esc(u.sid)}</code></td></tr>
<tr><th>Password entered at (auth_time)</th><td>${utc(u.authTime)}</td></tr>
<tr><th>This app's tokens issued at (iat)</th><td>${utc(u.iat)}</td></tr></table>
<p class="who">SSO works when all three apps show the <b>same session id</b> and the <b>same password time</b>.</p></div>`;
}

export const claimsTable = c => `<table>${Object.entries(c).map(([k, v]) =>
  `<tr><th>${esc(k)}</th><td><code>${esc(typeof v === 'object' ? JSON.stringify(v) : v)}</code></td></tr>`).join('')}</table>`;
