<?php
/**
 * Shows the QR code that sets up the phone. Open it once, right after uploading.
 *
 * The first browser that opens this page becomes the owner and can come back to add more phones.
 * Every other browser is refused. To start again, delete sms-gateway-config.php.
 */
require __DIR__ . '/sms-gateway.php';

header('Cache-Control: no-store');
header('X-Frame-Options: DENY');
header('Referrer-Policy: no-referrer');

$https = ($_SERVER['HTTPS'] ?? 'off') !== 'off' && ($_SERVER['HTTPS'] ?? '') !== ''
    || ($_SERVER['HTTP_X_FORWARDED_PROTO'] ?? '') === 'https';

$key = bin2hex(random_bytes(24));
$claim = sms_db()->prepare("INSERT OR IGNORE INTO sms_meta (name, value) VALUES ('owner', ?)");
$claim->execute([hash('sha256', $key)]);
if ($claim->rowCount() === 1) {
    setcookie('sms_owner', $key, [
        'expires' => time() + 31536000, 'path' => '/', 'secure' => $https, 'httponly' => true, 'samesite' => 'Strict',
    ]);
} elseif (!hash_equals(sms_meta('owner'), hash('sha256', (string) ($_COOKIE['sms_owner'] ?? '')))) {
    http_response_code(403);
    header('Content-Type: text/plain; charset=utf-8');
    exit("Setup was already opened in another browser.\nUse that browser, or delete sms-gateway-config.php on the server to start again.");
}

if (isset($_GET['status'])) {
    sms_json(['last_seen' => sms_meta('last_seen')]);
    exit;
}

$folder = rtrim(str_replace('\\', '/', dirname($_SERVER['SCRIPT_NAME'])), '/');
$setup = [
    'server_url' => ($https ? 'https' : 'http') . '://' . $_SERVER['HTTP_HOST'] . $folder . '/sms-gateway.php',
    'token' => sms_config()['token'],
];
header('Content-Type: text/html; charset=utf-8');
echo strtr(file_get_contents(__DIR__ . '/setup.html'), [
    '__SETUP__' => json_encode($setup, JSON_HEX_TAG | JSON_HEX_AMP | JSON_UNESCAPED_SLASHES),
    '__STATUS__' => 'setup.php?status=1',
    '__QR_JS__' => 'qrcode.js',
]);
