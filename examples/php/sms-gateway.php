<?php
/**
 * OmniGateway SMS - PHP server (PHP 8+ with SQLite).
 *
 * 1. Upload this folder to your site.
 * 2. Open setup.php in your browser, for example https://example.com/sms/setup.php
 * 3. Scan the QR code with the app. Done.
 *
 * Queue an SMS from your own code:
 *     require 'sms/sms-gateway.php';
 *     $id = queue_sms('+447700900123', 'Your order is ready');
 */

/** Token and database file. Made automatically on first use, or set by environment variables. */
function sms_config(): array
{
    static $config = null;
    if ($config !== null) {
        return $config;
    }
    $file = __DIR__ . '/sms-gateway-config.php';
    if (!getenv('SMS_GATEWAY_TOKEN') || !getenv('SMS_GATEWAY_DB')) {
        // A .php file, so opening it in a browser shows nothing. "x" lets only one request create it.
        $handle = is_file($file) ? false : @fopen($file, 'x');
        if ($handle) {
            $new = ['token' => 'ogw_' . bin2hex(random_bytes(24)), 'db' => 'sms-' . bin2hex(random_bytes(12)) . '.sqlite'];
            fwrite($handle, '<?php return ' . var_export($new, true) . ";\n");
            fclose($handle);
            @chmod($file, 0600);
        }
        if (!is_file($file)) {
            throw new RuntimeException('PHP cannot write to the folder ' . __DIR__ . '. Allow it, then try again.');
        }
        $saved = require $file;
    }
    return $config = [
        'token' => getenv('SMS_GATEWAY_TOKEN') ?: $saved['token'],
        'db' => getenv('SMS_GATEWAY_DB') ?: __DIR__ . '/' . $saved['db'],
    ];
}

function sms_db(): PDO
{
    static $db = null;
    if ($db === null) {
        $db = new PDO('sqlite:' . sms_config()['db'], null, null, [PDO::ATTR_ERRMODE => PDO::ERRMODE_EXCEPTION]);
        $db->exec('PRAGMA busy_timeout = 5000');
        $db->exec("CREATE TABLE IF NOT EXISTS sms_jobs (
            id INTEGER PRIMARY KEY AUTOINCREMENT,
            recipient TEXT NOT NULL,
            message TEXT NOT NULL,
            status TEXT NOT NULL DEFAULT 'pending',
            error TEXT,
            created_at TEXT DEFAULT CURRENT_TIMESTAMP,
            updated_at TEXT
        )");
        $db->exec('CREATE TABLE IF NOT EXISTS sms_meta (name TEXT PRIMARY KEY, value TEXT NOT NULL)');
    }
    return $db;
}

function sms_meta(string $name): string
{
    $query = sms_db()->prepare('SELECT value FROM sms_meta WHERE name = ?');
    $query->execute([$name]);
    return (string) $query->fetchColumn();
}

/** Add one SMS to the queue. The phone picks it up on its next check. */
function queue_sms(string $recipient, string $message): int
{
    sms_db()->prepare('INSERT INTO sms_jobs (recipient, message) VALUES (?, ?)')->execute([$recipient, $message]);
    return (int) sms_db()->lastInsertId();
}

function sms_json(array $data, int $code = 200): void
{
    http_response_code($code);
    header('Content-Type: application/json');
    echo json_encode($data);
}

/** Accepts any of the three login methods offered by the app. */
function sms_token_ok(): bool
{
    $expected = sms_config()['token'];
    $given = $_SERVER['HTTP_X_GATEWAY_TOKEN'] ?? $_SERVER['HTTP_X_API_KEY'] ?? '';
    if ($given === '' && preg_match('/^Bearer\s+(.+)$/i', $_SERVER['HTTP_AUTHORIZATION'] ?? '', $m)) {
        $given = $m[1];
    }
    return $expected !== '' && hash_equals($expected, $given);
}

function sms_handle_request(): void
{
    if (!sms_token_ok()) {
        sms_json(['error' => 'Unauthorized'], 401);
        return;
    }

    // The phone reports what happened to an SMS
    if ($_SERVER['REQUEST_METHOD'] === 'POST') {
        $body = json_decode(file_get_contents('php://input'), true) ?: [];
        $allowed = ['sent', 'failed', 'unknown', 'delivered', 'undelivered'];
        if (!isset($body['job_id']) || !in_array($body['status'] ?? '', $allowed, true)) {
            sms_json(['error' => 'job_id and a valid status are required'], 422);
            return;
        }
        sms_db()->prepare('UPDATE sms_jobs SET status = ?, error = ?, updated_at = CURRENT_TIMESTAMP WHERE id = ?')
            ->execute([$body['status'], $body['error'] ?? null, $body['job_id']]);
        sms_json(['success' => true]);
        return;
    }

    // Lets the setup page show that the phone is connected
    sms_db()->prepare("REPLACE INTO sms_meta (name, value) VALUES ('last_seen', ?)")->execute([(string) microtime(true)]);

    // "Test connection" in the app: never hand out a real SMS
    if (isset($_GET['test'])) {
        sms_json(['has_job' => false]);
        return;
    }

    // The phone asks for the next SMS. The write lock stops two phones getting the same one.
    $db = sms_db();
    $db->exec('BEGIN IMMEDIATE');
    $job = $db->query("SELECT id, recipient, message FROM sms_jobs WHERE status = 'pending' ORDER BY id LIMIT 1")
        ->fetch(PDO::FETCH_ASSOC);
    if ($job) {
        $db->prepare("UPDATE sms_jobs SET status = 'processing', updated_at = CURRENT_TIMESTAMP WHERE id = ?")
            ->execute([$job['id']]);
    }
    $db->exec('COMMIT');
    sms_json($job ? ['has_job' => true, 'job' => $job] : ['has_job' => false]);
}

// Only answer HTTP requests made directly to this file, not when it is included by your code
if (PHP_SAPI !== 'cli' && realpath($_SERVER['SCRIPT_FILENAME']) === __FILE__) {
    sms_handle_request();
}
