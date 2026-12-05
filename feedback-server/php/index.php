<?php
// Serwer zgłoszeń ARMA Files w PHP — dla hostingu, na którym Node da się
// uruchomić tylko jako aplikację całej domeny (nazwa.pl bez wolnej domeny).
// Zachowanie jak w ../src (Node): te same pola, limity, kody błędów i treść
// zgłoszenia. E-mail zgłaszającego NIGDY nie trafia na GitHuba — tylko mailem.
//
//   GET  → {"ok":true}        (sprawdzenie, czy żyje)
//   POST → zgłoszenie z aplikacji, odpowiedź 201 {"ok":true,"number":…,"url":…}
//
// Konfiguracja: plik .env POZA katalogiem strony (ścieżka w ARMA_FEEDBACK_CONFIG
// albo ~/arma-zgloszenia-sekrety/.env), z katalogiem zasłoniętym .htaccess.

declare(strict_types=1);

const MAX_BODY_BYTES = 16 * 1024;
const LIMITS = ['title' => [3, 120], 'description' => [10, 5000], 'email' => 254, 'device' => 100];
const DEVICE_FIELDS = ['appVersion' => 'App', 'android' => 'Android', 'model' => 'Device', 'language' => 'Language'];
const EMAIL_RE = '/^[^\s@<>()",;:]+@[^\s@<>()",;:]+\.[^\s@<>()",;:]{2,}$/u';
// Znaki sterujące poza tabulatorem i nową linią oraz znaki kierunku tekstu.
const CONTROL_RE = '/[\x{0000}-\x{0008}\x{000B}\x{000C}\x{000E}-\x{001F}\x{007F}\x{202A}-\x{202E}\x{2066}-\x{2069}]/u';

function respond(int $status, array $payload, array $headers = []): void
{
    http_response_code($status);
    header('Content-Type: application/json; charset=utf-8');
    header('Cache-Control: no-store');
    header('X-Content-Type-Options: nosniff');
    // Hosting potrafi podmienić ciało odpowiedzi 4xx na własną stronę — nagłówek zostaje.
    if (isset($payload['error'])) header('X-Error-Code: ' . $payload['error']);
    foreach ($headers as $k => $v) header("$k: $v");
    echo json_encode($payload, JSON_UNESCAPED_UNICODE | JSON_UNESCAPED_SLASHES);
    exit;
}

function load_config(): array
{
    $file = getenv('ARMA_FEEDBACK_CONFIG') ?: dirname(__DIR__) . '/arma-zgloszenia-sekrety/.env';
    if (!is_readable($file)) respond(500, ['error' => 'server']);
    $config = [];
    foreach (preg_split('/\r?\n/', (string)file_get_contents($file)) as $raw) {
        $line = trim($raw);
        if ($line === '' || $line[0] === '#') continue;
        $eq = strpos($line, '=');
        if ($eq === false || $eq < 1) continue;
        $value = trim(substr($line, $eq + 1));
        if (strlen($value) >= 2 && ($value[0] === '"' || $value[0] === "'") && substr($value, -1) === $value[0]) {
            $value = substr($value, 1, -1);
        }
        $config[trim(substr($line, 0, $eq))] = $value;
    }
    foreach (['GITHUB_REPO', 'GITHUB_TOKEN', 'DATA_DIR', 'LIMIT_SALT'] as $key) {
        if (empty($config[$key])) respond(500, ['error' => 'server']);
    }
    return $config;
}

function clean($value, bool $multiline = false): string
{
    if (!is_string($value)) return '';
    $s = preg_replace('/\r\n?/', "\n", $value);
    $s = preg_replace(CONTROL_RE, '', $s) ?? '';
    if (!$multiline) $s = preg_replace('/\s+/u', ' ', $s) ?? '';
    return trim($s);
}

/** Zwraca ['ok'=>true,'report'=>…] albo ['ok'=>false,'field'=>…]. */
function validate_report($input): array
{
    if (!is_array($input) || array_is_list($input)) return ['ok' => false, 'field' => 'body'];
    $type = clean($input['type'] ?? null);
    if ($type !== 'bug' && $type !== 'feature') return ['ok' => false, 'field' => 'type'];
    $title = clean($input['title'] ?? null);
    $len = mb_strlen($title);
    if ($len < LIMITS['title'][0] || $len > LIMITS['title'][1]) return ['ok' => false, 'field' => 'title'];
    $description = clean($input['description'] ?? null, true);
    $len = mb_strlen($description);
    if ($len < LIMITS['description'][0] || $len > LIMITS['description'][1]) return ['ok' => false, 'field' => 'description'];
    $email = '';
    if (isset($input['email']) && $input['email'] !== '') {
        $email = clean($input['email']);
        if (mb_strlen($email) > LIMITS['email'] || !preg_match(EMAIL_RE, $email)) return ['ok' => false, 'field' => 'email'];
    }
    $device = [];
    $raw = is_array($input['device'] ?? null) ? $input['device'] : [];
    foreach (array_keys(DEVICE_FIELDS) as $key) {
        $v = clean($raw[$key] ?? null);
        if ($v !== '') $device[$key] = mb_substr($v, 0, LIMITS['device']);
    }
    return ['ok' => true, 'report' => compact('type', 'title', 'description', 'email', 'device')];
}

/** Limit zgłoszeń w pliku (skróty IP z solą, blokada flock). Null = wolno; liczba = sekundy do odczekania. */
function rate_limit(array $config, string $ip): ?int
{
    $dir = $config['DATA_DIR'];
    if (!is_dir($dir)) mkdir($dir, 0700, true);
    $handle = fopen("$dir/limits.json", 'c+');
    if ($handle === false) respond(500, ['error' => 'server']);
    flock($handle, LOCK_EX);
    try {
        $data = json_decode((string)stream_get_contents($handle), true) ?: [];
        $now = (int)floor(microtime(true) * 1000);
        $hour = 3600000;
        $day = 24 * $hour;
        $global = array_values(array_filter($data['global'] ?? [], fn($t) => $now - $t < $day));
        $ips = [];
        foreach ($data['ips'] ?? [] as $k => $times) {
            $kept = array_values(array_filter($times, fn($t) => $now - $t < $day));
            if ($kept) $ips[$k] = $kept;
        }
        $key = substr(hash_hmac('sha256', $ip, $config['LIMIT_SALT']), 0, 32);
        $mine = $ips[$key] ?? [];
        $lastHour = array_values(array_filter($mine, fn($t) => $now - $t < $hour));
        $wait = 0;
        if (count($lastHour) >= (int)($config['LIMIT_PER_IP_HOUR'] ?? 5)) $wait = $hour - ($now - min($lastHour));
        elseif (count($mine) >= (int)($config['LIMIT_PER_IP_DAY'] ?? 20)) $wait = $day - ($now - min($mine));
        elseif (count($global) >= (int)($config['LIMIT_GLOBAL_DAY'] ?? 100)) $wait = $day - ($now - min($global));
        if ($wait <= 0) {
            $mine[] = $now;
            $ips[$key] = $mine;
            $global[] = $now;
        }
        ftruncate($handle, 0);
        rewind($handle);
        fwrite($handle, json_encode(['ips' => (object)$ips, 'global' => $global]));
        fflush($handle);
        return $wait > 0 ? max(1, (int)ceil($wait / 1000)) : null;
    } finally {
        flock($handle, LOCK_UN);
        fclose($handle);
    }
}

/** „@nazwa” powiadomiłoby właściciela konta na GitHubie — znak zerowej szerokości temu zapobiega. */
function defuse_mentions(string $text): string
{
    return preg_replace('/@(?=[A-Za-z0-9-])/', "@\u{200B}", $text) ?? $text;
}

function issue_body(array $report): string
{
    $lines = [defuse_mentions($report['description']), '', '---'];
    $device = [];
    foreach (DEVICE_FIELDS as $key => $label) {
        if (!empty($report['device'][$key])) $device[] = "**$label:** " . defuse_mentions($report['device'][$key]);
    }
    if ($device) $lines[] = implode(' · ', $device);
    $lines[] = $report['email'] !== ''
        ? '_Sent from the app. The reporter left a contact address, shared privately with the maintainers._'
        : '_Sent from the app._';
    return implode("\n", $lines);
}

function create_issue(array $config, array $report): array
{
    $labels = [$report['type'] === 'bug' ? 'bug' : 'enhancement'];
    $extra = $config['GITHUB_LABEL'] ?? 'from-app';
    if ($extra !== '') $labels[] = $extra;
    $api = rtrim($config['GITHUB_API'] ?? 'https://api.github.com', '/');
    $ch = curl_init("$api/repos/{$config['GITHUB_REPO']}/issues");
    curl_setopt_array($ch, [
        CURLOPT_POST => true,
        CURLOPT_RETURNTRANSFER => true,
        CURLOPT_TIMEOUT => 15,
        CURLOPT_HTTPHEADER => [
            'Authorization: Bearer ' . $config['GITHUB_TOKEN'],
            'Accept: application/vnd.github+json',
            'X-GitHub-Api-Version: 2022-11-28',
            'Content-Type: application/json',
            'User-Agent: arma-files-feedback',
        ],
        CURLOPT_POSTFIELDS => json_encode([
            'title' => defuse_mentions($report['title']),
            'body' => issue_body($report),
            'labels' => $labels,
        ], JSON_UNESCAPED_UNICODE),
    ]);
    $body = curl_exec($ch);
    $status = (int)curl_getinfo($ch, CURLINFO_RESPONSE_CODE);
    curl_close($ch);
    if ($body === false || $status < 200 || $status >= 300) {
        error_log('[feedback] GitHub ' . $status . ': ' . substr((string)$body, 0, 300));
        return [];
    }
    $data = json_decode($body, true);
    return ['number' => (int)($data['number'] ?? 0), 'url' => (string)($data['html_url'] ?? '')];
}

/** Prywatna wiadomość do opiekunów: tylko tu trafia adres zgłaszającego, jako „Odpowiedz do”. */
function send_mail(array $config, array $report, array $issue): void
{
    $to = $config['MAIL_TO'] ?? '';
    if ($to === '') return;
    $from = $config['MAIL_FROM'] ?? $to;
    $kind = $report['type'] === 'bug' ? 'Błąd' : 'Pomysł';
    $device = '';
    foreach ($report['device'] as $k => $v) $device .= "$k: $v\n";
    $text = implode("\n", [
        "$kind zgłoszony z aplikacji.",
        "Zgłoszenie: {$issue['url']}",
        'Kontakt: ' . ($report['email'] !== '' ? $report['email'] : '(nie podano)'),
        '',
        $report['description'],
        '',
        $device,
    ]);
    $headers = [
        'From' => $from,
        'MIME-Version' => '1.0',
        'Content-Type' => 'text/plain; charset=UTF-8',
        'Content-Transfer-Encoding' => '8bit',
    ];
    // Adres już przeszedł walidację (bez znaków nowej linii), więc nie wstrzyknie nagłówka.
    if ($report['email'] !== '') $headers['Reply-To'] = $report['email'];
    $subject = '=?UTF-8?B?' . base64_encode("[ARMA Files] $kind #{$issue['number']}: {$report['title']}") . '?=';
    $envelope = preg_match('/<([^>]+)>/', $from, $m) ? $m[1] : $from;
    if (!mail($to, $subject, $text, $headers, '-f' . $envelope)) {
        error_log("[feedback] e-mail do #{$issue['number']} nie wyszedł");
    }
}

// ---- obsługa zapytania ------------------------------------------------------------

$method = $_SERVER['REQUEST_METHOD'] ?? 'GET';
if ($method === 'GET' || $method === 'HEAD') respond(200, ['ok' => true]);
if ($method !== 'POST') respond(405, ['error' => 'invalid'], ['Allow' => 'GET, POST']);

// Sito na przypadkowe boty — nie zabezpieczenie (nagłówek widać w otwartym kodzie).
if (strpos((string)($_SERVER['HTTP_X_ARMA_CLIENT'] ?? ''), 'arma-files/') !== 0) respond(400, ['error' => 'invalid']);
if (strpos((string)($_SERVER['CONTENT_TYPE'] ?? ''), 'application/json') !== 0) respond(415, ['error' => 'invalid']);

$raw = file_get_contents('php://input', false, null, 0, MAX_BODY_BYTES + 1);
if ($raw === false || strlen($raw) > MAX_BODY_BYTES) respond(413, ['error' => 'invalid']);
$input = json_decode($raw, true);
if ($input === null) respond(400, ['error' => 'invalid']);

// Bot dostaje „sukces”, żeby nie próbował dalej, a nic nie powstaje.
if (is_array($input) && is_string($input['website'] ?? null) && trim($input['website']) !== '') respond(201, ['ok' => true]);

$result = validate_report($input);
if (!$result['ok']) respond(400, ['error' => 'invalid', 'field' => $result['field']]);

$config = load_config();
$wait = rate_limit($config, (string)($_SERVER['REMOTE_ADDR'] ?? 'unknown'));
if ($wait !== null) respond(429, ['error' => 'rate_limited'], ['Retry-After' => (string)$wait]);

$issue = create_issue($config, $result['report']);
if (!$issue || $issue['number'] <= 0) respond(502, ['error' => 'upstream']);

send_mail($config, $result['report'], $issue);
respond(201, ['ok' => true, 'number' => $issue['number'], 'url' => $issue['url']]);
