<?php
// sso-php: Keycloak SSO test app (jumbojett/openid-connect-php). Front controller for `php -S ... public/index.php`.
// Start with ../../run-php.sh (loads apps.env and .env).
declare(strict_types=1);
require __DIR__ . '/../vendor/autoload.php';
require __DIR__ . '/../src/views.php';

use Jumbojett\OpenIDConnectClient;
use Jumbojett\OpenIDConnectClientException;

const ADMIN_GROUP = 'KC-Admins';
$APP = rtrim((string)getenv('PHP_URL'), '/');
foreach (['KC_ISSUER', 'KC_CLIENT_SECRET', 'PHP_URL', 'KC_CA_FILE'] as $k)
    if (!getenv($k)) { http_response_code(500); exit("Missing environment variable $k"); }

$VAR = __DIR__ . '/../var';
// Cookies are shared across ports on one host, so give this app's session cookie its own name.
session_name('sso_php_session');
session_save_path("$VAR/sessions");
session_set_cookie_params(['lifetime' => 0, 'path' => '/', 'httponly' => true, 'samesite' => 'Lax']);

function oidc(): OpenIDConnectClient {
    $c = new OpenIDConnectClient(getenv('KC_ISSUER'), getenv('KC_CLIENT_ID') ?: 'sso-php', getenv('KC_CLIENT_SECRET'));
    $c->setRedirectURL(rtrim(getenv('PHP_URL'), '/') . '/login.php');
    $c->addScope(['openid', 'profile', 'email']);
    $c->setCodeChallengeMethod('S256');
    $c->setCertPath(getenv('KC_CA_FILE'));      // trust LAB-ROOT-CA; peer and host verification stay on
    return $c;
}
function sid_file(string $sid): string { return __DIR__ . '/../var/sid-map/' . hash('sha256', $sid); }
function send(string $title, string $body, int $status = 200): void {
    http_response_code($status);
    echo page(esc($title), $_SESSION['user'] ?? null, $body);
}
function error_page(Throwable $e): void {
    error_log('sso-php: ' . $e->getMessage());
    send('Error', '<div class="card bad"><h2>Login error</h2><pre>' . esc($e->getMessage()) . '</pre><a class="btn" href="/">Back to home</a></div>', 500);
}

$path = parse_url($_SERVER['REQUEST_URI'], PHP_URL_PATH);
$method = $_SERVER['REQUEST_METHOD'];

// --- Back-channel logout: Keycloak calls this server-to-server, so there is no browser session here.
if ($path === '/backchannel-logout.php') {
    if ($method !== 'POST') { http_response_code(405); exit; }
    try {
        $o = oidc();
        if (!$o->verifyLogoutToken()) throw new RuntimeException('logout token claims invalid');
        $c = $o->getVerifiedClaims();
        if (empty($c->sid) || empty(((array)($c->events ?? []))['http://schemas.openid.net/event/backchannel-logout']))
            throw new RuntimeException('logout token has no sid or backchannel-logout event');
        $f = sid_file($c->sid);
        $ids = is_file($f) ? array_filter(explode("\n", file_get_contents($f))) : [];
        foreach ($ids as $id) {
            if (!preg_match('/^[A-Za-z0-9,-]+$/', $id)) continue;
            session_id($id); session_start(); session_destroy();
        }
        @unlink($f);
        error_log("sso-php: back-channel logout sid={$c->sid} -> " . count($ids) . ' local session(s) ended');
        header('Cache-Control: no-store');
        exit('ok');
    } catch (Throwable $e) {
        error_log('sso-php: back-channel logout rejected: ' . $e->getMessage());
        http_response_code(400); exit('invalid logout_token');
    }
}

session_start();
$u = $_SESSION['user'] ?? null;

switch ($path) {
    case '/':
        if (!$u) {
            send('Home', '<div class="card"><h2>You are not logged in</h2>
              <p>Click <b>Log in</b> to sign in with your AD account through Keycloak.
              If you already signed in to one of the other apps in this browser, you will come straight back
              without a password prompt. That\'s SSO.</p><a class="btn" href="/login.php">Log in</a></div>');
            break;
        }
        send('Home', user_card($u) . sso_card($u));
        break;

    case '/admin':
        if (!$u) { header('Location: /login.php'); exit; }
        if (!in_array(ADMIN_GROUP, $u['groups'], true)) {
            send('Forbidden', '<div class="card bad"><h2>403 Forbidden</h2><p>You are signed in as <b>' . esc($u['username'])
                . '</b>, but the admin page needs group <b>' . ADMIN_GROUP . '</b>.</p><p>Your groups: '
                . ($u['groups'] ? esc(implode(', ', $u['groups'])) : '<i>none</i>') . '</p></div>', 403);
            break;
        }
        send('Admin', '<div class="card good"><h2>Admin area</h2><p>Access granted: <b>' . esc($u['username'])
            . '</b> is a member of <b>' . ADMIN_GROUP . '</b>.</p></div>'
            . '<div class="card"><h2>All ID token claims</h2>' . claims_table($u['claims']) . '</div>');
        break;

    case '/login.php':                          // starts the login, and is also the registered callback
        try {
            $o = oidc();
            $o->authenticate();                 // first call redirects to Keycloak; on return it verifies the ID token
            $c = json_decode(json_encode($o->getVerifiedClaims()), true);
            session_regenerate_id(true);        // new session id after login (session fixation)
            $_SESSION = [
                'user' => [
                    'sub' => $c['sub'], 'username' => $c['preferred_username'] ?? '',
                    'name' => trim(($c['given_name'] ?? '') . ' ' . ($c['family_name'] ?? '')),
                    'email' => $c['email'] ?? '', 'groups' => $c['groups'] ?? [], 'sid' => $c['sid'] ?? null,
                    'authTime' => $c['auth_time'] ?? null, 'iat' => $c['iat'], 'claims' => $c,
                ],
                'id_token' => $o->getIdToken(),
            ];
            if (!empty($c['sid'])) file_put_contents(sid_file($c['sid']), session_id() . "\n", FILE_APPEND | LOCK_EX);
            header('Location: /');
        } catch (OpenIDConnectClientException $e) { error_page($e); }
        break;

    case '/logout':                             // POST only: the SameSite=Lax cookie isn't sent on cross-site POSTs
        if ($method !== 'POST') { header('Location: /'); exit; }
        $idToken = $_SESSION['id_token'] ?? null;
        $_SESSION = [];
        session_destroy();
        setcookie(session_name(), '', ['expires' => 1, 'path' => '/', 'httponly' => true, 'samesite' => 'Lax']);
        if (!$idToken) { header('Location: /'); exit; }
        try { oidc()->signOut($idToken, "$APP/"); }   // redirects to Keycloak's end-session endpoint
        catch (OpenIDConnectClientException $e) { error_page($e); }
        break;

    default:
        send('Not found', '<div class="card bad"><h2>404 Not found</h2></div>', 404);
}
