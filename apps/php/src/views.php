<?php
// HTML for the PHP app. The Node and Java apps render the same layout, so the three look alike.
function esc($s): string { return htmlspecialchars((string)($s ?? ''), ENT_QUOTES, 'UTF-8'); }
function utc(?int $t): string { return $t ? gmdate('Y-m-d H:i:s', $t) . ' UTC' : ''; }
function ago(int $s): string { return $s < 120 ? "$s s" : round($s / 60) . ' min'; }
const SSO_GAP = 15;   // seconds between password entry and token issue above which the login counts as SSO

function page(string $title, ?array $user, string $body): string {
    $apps = ['Node.js' => getenv('NODE_URL'), 'Java' => getenv('JAVA_URL'), 'PHP' => getenv('PHP_URL')];
    $links = '';
    foreach ($apps as $n => $u) $links .= '<a class="' . ($n === 'PHP' ? 'me' : '') . '" href="' . esc($u) . '/">' . $n . '</a>';
    $who = $user
        ? '<span class="who">' . esc($user['username']) . '</span><form method="post" action="/logout"><button>Log out</button></form>'
        : '<a class="btn" href="/login.php">Log in</a>';
    $css = file_get_contents(__DIR__ . '/style.css');
    return <<<HTML
<!DOCTYPE html><html lang="en"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<title>{$title} · SSO test · PHP</title><style>:root{--c:#777bb4}{$css}</style></head><body>
<header><span class="badge">PHP app</span>
<nav><a href="/">Home</a><a href="/admin">Admin</a></nav>
<span class="apps">Apps: {$links}</span>
{$who}
</header><main>{$body}</main></body></html>
HTML;
}

function user_card(array $u): string {
    $groups = $u['groups'] ? implode('', array_map(fn($g) => '<span class="tag">' . esc($g) . '</span>', $u['groups'])) : '<i>none</i>';
    return '<div class="card"><h2>Signed in as ' . esc($u['username']) . '</h2><table>'
        . '<tr><th>Username</th><td>' . esc($u['username']) . '</td></tr>'
        . '<tr><th>Name</th><td>' . esc($u['name']) . '</td></tr>'
        . '<tr><th>Email</th><td>' . esc($u['email']) . '</td></tr>'
        . '<tr><th>Groups</th><td>' . $groups . '</td></tr>'
        . '<tr><th>User id (sub)</th><td><code>' . esc($u['sub']) . '</code></td></tr></table></div>';
}

function sso_card(array $u): string {
    $sso = $u['authTime'] && $u['iat'] - $u['authTime'] > SSO_GAP;
    $h = $sso ? '✔ Signed in by SSO: no password was asked for this app' : 'You entered your password for this login';
    $p = $sso
        ? 'Keycloak already had a session for you (password entered ' . ago($u['iat'] - $u['authTime']) . " before this app's login), so it sent you straight back."
        : 'This app started the Keycloak session. Now open the other apps above: they should log you in without a password prompt.';
    return '<div class="card ' . ($sso ? 'good' : 'info') . "\"><h2>$h</h2><p>$p</p><table>"
        . '<tr><th>Keycloak session id (sid)</th><td><code>' . esc($u['sid']) . '</code></td></tr>'
        . '<tr><th>Password entered at (auth_time)</th><td>' . utc($u['authTime']) . '</td></tr>'
        . "<tr><th>This app's tokens issued at (iat)</th><td>" . utc($u['iat']) . '</td></tr></table>'
        . '<p class="who">SSO works when all three apps show the <b>same session id</b> and the <b>same password time</b>.</p></div>';
}

function claims_table(array $c): string {
    $rows = '';
    foreach ($c as $k => $v) $rows .= '<tr><th>' . esc($k) . '</th><td><code>' . esc(is_scalar($v) ? $v : json_encode($v, JSON_UNESCAPED_SLASHES)) . '</code></td></tr>';
    return "<table>$rows</table>";
}
