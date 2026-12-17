<?php
if (!isset($_SESSION['user']) || ($_SESSION['data'] -> guid != ADMIN_GUID)) exit;

require_once(__DIR__ . '/../include/bots_store.php');

function bots_h($value): string
{
    return htmlspecialchars((string) $value, ENT_QUOTES, 'UTF-8');
}

function bots_split_lines($text): array
{
    $text = str_replace(["\r\n", "\r"], "\n", (string) $text);
    $out = [];
    foreach (explode("\n", $text) as $line) {
        $line = trim($line);
        if ($line !== '') {
            $out[] = $line;
        }
    }
    return $out;
}

function bots_parse_int_list($text): array
{
    $out = [];
    foreach (preg_split('/[\s,;]+/', (string) $text, -1, PREG_SPLIT_NO_EMPTY) as $part) {
        if (!preg_match('/^\d+$/', $part)) {
            continue;
        }
        $value = (int) $part;
        if ($value > 0) {
            $out[] = $value;
        }
    }
    return $out;
}

function bots_parse_cast($text): array
{
    $out = [];
    foreach (preg_split('/[\r\n,;]+/', (string) $text, -1, PREG_SPLIT_NO_EMPTY) as $part) {
        $name = trim($part);
        if ($name !== '' && !in_array($name, $out, true)) {
            $out[] = $name;
        }
    }
    return $out;
}

/**
 * @return array<int, array{from:string,text:string,delayMs:int}>
 */
function bots_parse_story_lines($text): array
{
    $text = str_replace(["\r\n", "\r"], "\n", (string) $text);
    $lines = [];
    $number = 0;
    foreach (explode("\n", $text) as $raw) {
        $number++;
        $raw = trim($raw);
        if ($raw === '') {
            continue;
        }
        $parts = explode('|', $raw, 3);
        if (count($parts) === 2) {
            $from = trim($parts[0]);
            $delay = 2400;
            $message = trim($parts[1]);
        } elseif (count($parts) === 3) {
            $from = trim($parts[0]);
            if (!preg_match('/^\d+$/', trim($parts[1]))) {
                throw new InvalidArgumentException("Ligne $number : le delai doit etre un nombre de millisecondes.");
            }
            $delay = (int) trim($parts[1]);
            $message = trim($parts[2]);
        } else {
            throw new InvalidArgumentException("Ligne $number : format attendu 'Personnage | delai_ms | texte'.");
        }
        if ($from === '' || $message === '') {
            throw new InvalidArgumentException("Ligne $number : personnage ou texte manquant.");
        }
        $lines[] = ['from' => $from, 'text' => $message, 'delayMs' => $delay];
    }
    if (empty($lines)) {
        throw new InvalidArgumentException('La conversation doit contenir au moins une replique.');
    }
    return $lines;
}

function bots_map_label($mapId, array $labels): string
{
    $mapId = (int) $mapId;
    if (isset($labels[$mapId]) && $labels[$mapId] !== '') {
        return $labels[$mapId] . ' (#' . $mapId . ')';
    }
    return '#' . $mapId;
}

function bots_build_map_labels(array $config, $jiva, $login): array
{
    $ids = [];
    foreach ($config['bots'] as $bot) {
        if (!is_array($bot)) continue;
        if (!empty($bot['mapId'])) $ids[(int) $bot['mapId']] = true;
        foreach (($bot['route'] ?? []) as $routeMap) {
            if ((int) $routeMap > 0) $ids[(int) $routeMap] = true;
        }
    }
    foreach ($config['conversations'] as $conv) {
        if (is_array($conv) && !empty($conv['mapId'])) $ids[(int) $conv['mapId']] = true;
    }
    if (empty($ids) || !($jiva instanceof PDO)) {
        return [];
    }
    try {
        $list = implode(',', array_keys($ids));
        $rows = $jiva->query("SELECT id, mappos FROM maps WHERE id IN ($list)")->fetchAll(PDO::FETCH_ASSOC);
        $subIds = [];
        foreach ($rows as $row) {
            $parts = explode(',', (string) ($row['mappos'] ?? ''));
            if (isset($parts[2]) && (int) $parts[2] > 0) {
                $subIds[(int) $parts[2]] = true;
            }
        }
        $subNames = [];
        if (!empty($subIds) && $login instanceof PDO) {
            $subList = implode(',', array_keys($subIds));
            foreach ($login->query("SELECT id, name FROM subarea_data WHERE id IN ($subList)")->fetchAll(PDO::FETCH_ASSOC) as $sub) {
                $subNames[(int) $sub['id']] = (string) $sub['name'];
            }
        }
        $labels = [];
        foreach ($rows as $row) {
            $parts = explode(',', (string) ($row['mappos'] ?? ''));
            $subId = isset($parts[2]) ? (int) $parts[2] : 0;
            if (isset($subNames[$subId])) {
                $labels[(int) $row['id']] = $subNames[$subId];
            }
        }
        return $labels;
    } catch (Throwable $e) {
        return [];
    }
}

function bots_clean_deleted_bot(array &$config, string $name): int
{
    $removedConversations = 0;
    foreach (['conversations', 'incarnamConversations'] as $key) {
        $kept = [];
        foreach ($config[$key] as $conv) {
            $cast = [];
            foreach (($conv['cast'] ?? []) as $member) {
                if ($member !== $name) $cast[] = $member;
            }
            $lines = [];
            foreach (($conv['lines'] ?? []) as $line) {
                if (($line['from'] ?? '') !== $name) $lines[] = $line;
            }
            if (empty($cast) || empty($lines)) {
                $removedConversations++;
                continue;
            }
            $conv['cast'] = array_values($cast);
            $conv['lines'] = array_values($lines);
            $kept[] = $conv;
        }
        $config[$key] = $kept;
    }
    return $removedConversations;
}

function bots_rename_in_conversations(array &$config, string $oldName, string $newName): void
{
    if ($oldName === '' || $oldName === $newName) return;
    foreach (['conversations', 'incarnamConversations'] as $key) {
        foreach ($config[$key] as $ci => $conv) {
            if (is_array($conv['cast'] ?? null)) {
                foreach ($conv['cast'] as $memberIndex => $member) {
                    if ($member === $oldName) $config[$key][$ci]['cast'][$memberIndex] = $newName;
                }
            }
            if (is_array($conv['lines'] ?? null)) {
                foreach ($conv['lines'] as $lineIndex => $line) {
                    if (($line['from'] ?? '') === $oldName) $config[$key][$ci]['lines'][$lineIndex]['from'] = $newName;
                }
            }
        }
    }
}

function bots_form_from_bot(array $bot): array
{
    $colors = $bot['colors'] ?? ['-1', '-1', '-1'];
    $colors = array_pad(is_array($colors) ? array_values($colors) : [], 3, '-1');
    return [
        'name' => (string) ($bot['name'] ?? ''),
        'enabled' => !array_key_exists('enabled', $bot) || (bool) $bot['enabled'],
        'breed' => (int) ($bot['breed'] ?? 1),
        'sex' => (int) ($bot['sex'] ?? 0),
        'level' => (int) ($bot['level'] ?? 1),
        'colors' => array_map('strval', $colors),
        'traveler' => !empty($bot['traveler']),
        'mapId' => (int) ($bot['mapId'] ?? 0),
        'cell' => (int) ($bot['cell'] ?? 0),
        'route' => implode(', ', array_map('intval', is_array($bot['route'] ?? null) ? $bot['route'] : [])),
        'teleport_back' => !empty($bot['teleportBack']),
        'return_cell' => (int) ($bot['returnCell'] ?? 0),
        'dwell_min' => (int) ($bot['dwellMinMs'] ?? 6000),
        'dwell_max' => (int) ($bot['dwellMaxMs'] ?? 20000),
        'start_index' => (int) ($bot['startIndex'] ?? 0),
        'phrases' => implode("\n", is_array($bot['phrases'] ?? null) ? $bot['phrases'] : []),
        'greetings' => implode("\n", is_array($bot['greetings'] ?? null) ? $bot['greetings'] : []),
    ];
}

function bots_form_default(): array
{
    return bots_form_from_bot([
        'name' => '', 'enabled' => true, 'breed' => 1, 'sex' => 0, 'level' => 1,
        'colors' => ['-1', '-1', '-1'], 'mapId' => 0, 'cell' => 0,
    ]);
}

function bots_form_from_request(): array
{
    $colors = [];
    for ($i = 0; $i < 3; $i++) {
        $colors[] = (string) ($_POST['color' . $i] ?? '-1');
    }
    return [
        'name' => trim((string) ($_POST['name'] ?? '')),
        'enabled' => isset($_POST['enabled']),
        'breed' => (int) ($_POST['breed'] ?? 1),
        'sex' => (int) ($_POST['sex'] ?? 0),
        'level' => (int) ($_POST['level'] ?? 1),
        'colors' => $colors,
        'traveler' => isset($_POST['traveler']),
        'mapId' => (int) ($_POST['mapId'] ?? 0),
        'cell' => isset($_POST['traveler']) ? (int) ($_POST['cell_traveler'] ?? 0) : (int) ($_POST['cell'] ?? 0),
        'route' => (string) ($_POST['route'] ?? ''),
        'teleport_back' => isset($_POST['teleport_back']),
        'return_cell' => (int) ($_POST['return_cell'] ?? 0),
        'dwell_min' => (int) ($_POST['dwell_min'] ?? 6000),
        'dwell_max' => (int) ($_POST['dwell_max'] ?? 20000),
        'start_index' => (int) ($_POST['start_index'] ?? 0),
        'phrases' => (string) ($_POST['phrases'] ?? ''),
        'greetings' => (string) ($_POST['greetings'] ?? ''),
    ];
}

function bots_conv_form_from_conv(array $conv): array
{
    $cast = is_array($conv['cast'] ?? null) ? $conv['cast'] : [];
    $lines = [];
    foreach (($conv['lines'] ?? []) as $line) {
        $lines[] = (string) ($line['from'] ?? '') . '|' . (int) ($line['delayMs'] ?? 2400) . '|' . (string) ($line['text'] ?? '');
    }
    return [
        'id' => (string) ($conv['id'] ?? ''),
        'enabled' => !array_key_exists('enabled', $conv) || (bool) $conv['enabled'],
        'mapId' => (int) ($conv['mapId'] ?? 0),
        'cooldown' => (int) ($conv['cooldownSeconds'] ?? 120),
        'cast' => implode(', ', $cast),
        'lines_text' => implode("\n", $lines),
    ];
}

function bots_conv_default(): array
{
    return ['id' => '', 'enabled' => true, 'mapId' => 0, 'cooldown' => 120, 'cast' => '', 'lines_text' => ''];
}

function bots_conv_form_from_request(): array
{
    return [
        'id' => trim((string) ($_POST['id'] ?? '')),
        'enabled' => isset($_POST['enabled']),
        'mapId' => (int) ($_POST['mapId'] ?? 0),
        'cooldown' => (int) ($_POST['cooldown'] ?? 120),
        'cast' => (string) ($_POST['cast'] ?? ''),
        'lines_text' => (string) ($_POST['lines_text'] ?? ''),
    ];
}

if (empty($_SESSION['bots_csrf'])) {
    $_SESSION['bots_csrf'] = bin2hex(random_bytes(24));
}
$csrf = $_SESSION['bots_csrf'];
$messages = [];
$errors = [];
$requestedTab = isset($_GET['tab']) ? (string) $_GET['tab'] : 'bots';
$activeTab = in_array($requestedTab, ['bots', 'conversations', 'settings', 'raw'], true) ? $requestedTab : 'bots';
$showBotForm = false;
$editBotName = isset($_GET['edit']) ? (string) $_GET['edit'] : null;
$botForm = bots_form_default();
$botFormTitle = 'Nouveau bot';

$showConvForm = false;
$convFormKind = isset($_GET['conv_kind']) && $_GET['conv_kind'] === 'incarnam' ? 'incarnam' : 'local';
$convFormIndex = isset($_GET['conv_index']) ? (int) $_GET['conv_index'] : -1;
$convForm = bots_conv_default();
$convFormTitle = 'Nouvelle conversation';

try {
    $config = BotsStore::load();
} catch (Throwable $e) {
    $config = null;
    $errors[] = $e->getMessage();
}

$postFailedBot = false;
$postFailedConv = false;

if ($config !== null && ($_SERVER['REQUEST_METHOD'] ?? '') === 'POST' && isset($_POST['action'])) {
    $action = (string) $_POST['action'];
    try {
        if (!isset($_POST['csrf']) || !hash_equals($csrf, (string) $_POST['csrf'])) {
            throw new RuntimeException('Jeton de securite invalide, rechargez la page.');
        }

        switch ($action) {
            case 'save_bot': {
                $originalName = trim((string) ($_POST['original_name'] ?? ''));
                $name = trim((string) ($_POST['name'] ?? ''));
                if ($name === '') {
                    throw new InvalidArgumentException('Le nom du bot est obligatoire.');
                }
                if (mb_strlen($name, 'UTF-8') > 40) {
                    throw new InvalidArgumentException('Le nom du bot ne doit pas depasser 40 caracteres.');
                }
                if (preg_match('/[\r\n\t|<>]/', $name)) {
                    throw new InvalidArgumentException('Le nom contient des caracteres interdits.');
                }

                $existingIndex = null;
                if ($originalName !== '') {
                    foreach ($config['bots'] as $i => $existingBot) {
                        if (($existingBot['name'] ?? '') === $originalName) {
                            $existingIndex = $i;
                            break;
                        }
                    }
                    if ($existingIndex === null) {
                        throw new InvalidArgumentException('Bot introuvable : ' . $originalName);
                    }
                }
                foreach ($config['bots'] as $i => $existingBot) {
                    if ($i === $existingIndex) continue;
                    if (strcasecmp((string) ($existingBot['name'] ?? ''), $name) === 0) {
                        throw new InvalidArgumentException('Un bot porte deja ce nom : ' . $name);
                    }
                }

                $breed = (int) ($_POST['breed'] ?? 1);
                $sex = (int) ($_POST['sex'] ?? 0);
                $level = (int) ($_POST['level'] ?? 1);
                if ($breed < 1 || $breed > 12) throw new InvalidArgumentException('Classe invalide (1 a 12).');
                if ($sex !== 0 && $sex !== 1) throw new InvalidArgumentException('Sexe invalide.');
                if ($level < 1 || $level > 200) throw new InvalidArgumentException('Niveau invalide (1 a 200).');

                $colors = [];
                for ($i = 0; $i < 3; $i++) {
                    $c = strtolower(trim((string) ($_POST['color' . $i] ?? '-1')));
                    if ($c === '' || $c === '-1' || $c === 'none') {
                        $colors[] = '-1';
                    } elseif (preg_match('/^[0-9a-f]{6}$/', $c)) {
                        $colors[] = $c;
                    } else {
                        throw new InvalidArgumentException("Couleur $i invalide : utilisez 6 caracteres hexadecimaux ou -1.");
                    }
                }

                $traveler = isset($_POST['traveler']);
                $cell = max(0, (int) ($traveler ? ($_POST['cell_traveler'] ?? 0) : ($_POST['cell'] ?? 0)));
                $bot = [
                    'name' => $name,
                    'enabled' => isset($_POST['enabled']),
                    'breed' => $breed,
                    'sex' => $sex,
                    'level' => $level,
                    'colors' => $colors,
                ];
                if ($traveler) {
                    $route = bots_parse_int_list($_POST['route'] ?? '');
                    if (count($route) < 2) {
                        throw new InvalidArgumentException('Un bot voyageur doit avoir une route d\'au moins deux identifiants de carte.');
                    }
                    $bot['traveler'] = true;
                    $bot['route'] = $route;
                    if (isset($_POST['teleport_back'])) {
                        $bot['teleportBack'] = true;
                        if ($cell > 0) $bot['cell'] = $cell;
                        $returnCell = max(0, (int) ($_POST['return_cell'] ?? 0));
                        if ($returnCell > 0) $bot['returnCell'] = $returnCell;
                        $dwellMin = max(0, (int) ($_POST['dwell_min'] ?? 6000));
                        $dwellMax = max($dwellMin, (int) ($_POST['dwell_max'] ?? 20000));
                        $bot['dwellMinMs'] = $dwellMin;
                        $bot['dwellMaxMs'] = $dwellMax;
                    } elseif ($cell > 0) {
                        $bot['cell'] = $cell;
                    }
                    $startIndex = max(0, min(count($route) - 1, (int) ($_POST['start_index'] ?? 0)));
                    if ($startIndex > 0) $bot['startIndex'] = $startIndex;
                } else {
                    $mapId = (int) ($_POST['mapId'] ?? 0);
                    if ($mapId <= 0) {
                        throw new InvalidArgumentException('Une carte (mapId) est obligatoire pour un bot statique.');
                    }
                    $bot['mapId'] = $mapId;
                    if ($cell > 0) $bot['cell'] = $cell;
                }

                $phrases = bots_split_lines($_POST['phrases'] ?? '');
                $greetings = bots_split_lines($_POST['greetings'] ?? '');
                if (!empty($phrases)) $bot['phrases'] = $phrases;
                if (!empty($greetings)) $bot['greetings'] = $greetings;

                if ($existingIndex === null) {
                    $config['bots'][] = $bot;
                    $messages[] = 'Bot « ' . $name . ' » ajoute.';
                } else {
                    $config['bots'][$existingIndex] = $bot;
                    bots_rename_in_conversations($config, $originalName, $name);
                    $messages[] = 'Bot « ' . $name . ' » mis a jour.';
                }
                BotsStore::save($config);
                $config = BotsStore::load();
                $messages[] = 'Configuration enregistree, le serveur de jeu va l\'appliquer automatiquement.';
                break;
            }

            case 'toggle_bot': {
                $name = (string) ($_POST['name'] ?? '');
                $found = false;
                foreach ($config['bots'] as $i => $bot) {
                    if (($bot['name'] ?? '') === $name) {
                        $enabled = !array_key_exists('enabled', $bot) || (bool) $bot['enabled'];
                        $config['bots'][$i]['enabled'] = !$enabled;
                        $messages[] = 'Bot « ' . $name . ' » ' . ($enabled ? 'desactive' : 'active') . '.';
                        $found = true;
                        break;
                    }
                }
                if (!$found) throw new InvalidArgumentException('Bot introuvable : ' . $name);
                BotsStore::save($config);
                $config = BotsStore::load();
                break;
            }

            case 'delete_bot': {
                $name = (string) ($_POST['name'] ?? '');
                $found = false;
                foreach ($config['bots'] as $i => $bot) {
                    if (($bot['name'] ?? '') === $name) {
                        array_splice($config['bots'], $i, 1);
                        $found = true;
                        break;
                    }
                }
                if (!$found) throw new InvalidArgumentException('Bot introuvable : ' . $name);
                $removedConvs = bots_clean_deleted_bot($config, $name);
                BotsStore::save($config);
                $config = BotsStore::load();
                $messages[] = 'Bot « ' . $name . ' » supprime.' . ($removedConvs > 0 ? ' ' . $removedConvs . ' conversation(s) vide(s) ont ete supprimees.' : '');
                break;
            }

            case 'save_settings': {
                $cooldown = (int) ($_POST['greetingCooldownMinutes'] ?? 10);
                if ($cooldown < 0 || $cooldown > 1440) {
                    throw new InvalidArgumentException('Le delai de salutation doit etre entre 0 et 1440 minutes.');
                }
                $config['greetingCooldownMinutes'] = $cooldown;
                $config['phrases'] = bots_split_lines($_POST['phrases'] ?? '');
                $config['incarnamMessages'] = bots_split_lines($_POST['incarnamMessages'] ?? '');
                $config['greetings'] = bots_split_lines($_POST['greetings'] ?? '');
                BotsStore::save($config);
                $config = BotsStore::load();
                $messages[] = 'Phrases et reglages globaux enregistres.';
                break;
            }

            case 'save_conversation': {
                $kind = ($_POST['kind'] ?? '') === 'incarnam' ? 'incarnam' : 'local';
                $key = $kind === 'incarnam' ? 'incarnamConversations' : 'conversations';
                $index = (int) ($_POST['index'] ?? -1);
                $id = trim((string) ($_POST['id'] ?? ''));
                if ($id === '' || !preg_match('/^[A-Za-z0-9_-]+$/', $id)) {
                    throw new InvalidArgumentException('Identifiant de conversation invalide (lettres, chiffres, _ et - uniquement).');
                }
                foreach ($config[$key] as $i => $conv) {
                    if ($i !== $index && (string) ($conv['id'] ?? '') === $id) {
                        throw new InvalidArgumentException('Une conversation porte deja cet identifiant : ' . $id);
                    }
                }
                $cast = bots_parse_cast($_POST['cast'] ?? '');
                if (empty($cast)) {
                    throw new InvalidArgumentException('Le casting doit contenir au moins un bot.');
                }
                $knownBots = [];
                foreach ($config['bots'] as $bot) {
                    $knownBots[(string) ($bot['name'] ?? '')] = true;
                }
                foreach ($cast as $member) {
                    if (!isset($knownBots[$member])) {
                        throw new InvalidArgumentException('Bot inconnu dans le casting : ' . $member);
                    }
                }
                $lines = bots_parse_story_lines($_POST['lines_text'] ?? '');
                foreach ($lines as $line) {
                    if (!in_array($line['from'], $cast, true)) {
                        throw new InvalidArgumentException($line['from'] . ' parle mais ne fait pas partie du casting.');
                    }
                }
                $conv = [
                    'id' => $id,
                    'enabled' => isset($_POST['enabled']),
                ];
                if ($kind === 'local') {
                    $conv['mapId'] = max(0, (int) ($_POST['mapId'] ?? 0));
                }
                $conv['cast'] = $cast;
                $conv['cooldownSeconds'] = max(20, (int) ($_POST['cooldown'] ?? 120));
                $conv['lines'] = $lines;

                if ($index >= 0 && $index < count($config[$key])) {
                    $config[$key][$index] = $conv;
                    $messages[] = 'Conversation « ' . $id . ' » mise a jour.';
                } elseif ($index < 0) {
                    $config[$key][] = $conv;
                    $messages[] = 'Conversation « ' . $id . ' » ajoutee.';
                } else {
                    throw new InvalidArgumentException('Conversation introuvable.');
                }
                BotsStore::save($config);
                $config = BotsStore::load();
                break;
            }

            case 'toggle_conversation':
            case 'delete_conversation': {
                $kind = ($_POST['kind'] ?? '') === 'incarnam' ? 'incarnam' : 'local';
                $key = $kind === 'incarnam' ? 'incarnamConversations' : 'conversations';
                $index = (int) ($_POST['index'] ?? -1);
                if ($index < 0 || $index >= count($config[$key])) {
                    throw new InvalidArgumentException('Conversation introuvable.');
                }
                $id = (string) ($config[$key][$index]['id'] ?? '');
                if ($action === 'delete_conversation') {
                    array_splice($config[$key], $index, 1);
                    $messages[] = 'Conversation « ' . $id . ' » supprimee.';
                } else {
                    $enabled = !array_key_exists('enabled', $config[$key][$index]) || (bool) $config[$key][$index]['enabled'];
                    $config[$key][$index]['enabled'] = !$enabled;
                    $messages[] = 'Conversation « ' . $id . ' » ' . ($enabled ? 'desactivee' : 'activee') . '.';
                }
                BotsStore::save($config);
                $config = BotsStore::load();
                break;
            }

            case 'raw_save': {
                $raw = (string) ($_POST['raw_json'] ?? '');
                try {
                    $decoded = json_decode($raw, true, 512, JSON_THROW_ON_ERROR);
                } catch (JsonException $e) {
                    throw new InvalidArgumentException('JSON invalide : ' . $e->getMessage());
                }
                if (!is_array($decoded)) {
                    throw new InvalidArgumentException('La configuration doit etre un objet JSON.');
                }
                foreach (['bots', 'conversations', 'incarnamConversations', 'phrases', 'incarnamMessages', 'greetings'] as $requiredArray) {
                    if (!is_array($decoded[$requiredArray] ?? null)) {
                        throw new InvalidArgumentException('Le champ « ' . $requiredArray . ' » doit etre un tableau.');
                    }
                }
                $config = $decoded;
                BotsStore::save($config);
                $config = BotsStore::load();
                $messages[] = 'JSON brut enregistre.';
                break;
            }

            case 'reload_game': {
                BotsStore::save($config);
                $config = BotsStore::load();
                $messages[] = 'Rechargement demande : le serveur de jeu appliquera la configuration sous quelques secondes.';
                break;
            }

            default:
                throw new InvalidArgumentException('Action inconnue.');
        }
    } catch (Throwable $e) {
        $errors[] = $e->getMessage();
        if (($action ?? '') === 'save_bot') {
            $postFailedBot = true;
            $activeTab = 'bots';
            $showBotForm = true;
            $editBotName = (string) ($_POST['original_name'] ?? '');
            $botForm = bots_form_from_request();
            $botFormTitle = $editBotName === '' ? 'Nouveau bot' : 'Modifier ' . $editBotName;
        } elseif (($action ?? '') === 'save_conversation') {
            $postFailedConv = true;
            $activeTab = 'conversations';
            $showConvForm = true;
            $convFormKind = ($_POST['kind'] ?? '') === 'incarnam' ? 'incarnam' : 'local';
            $convFormIndex = (int) ($_POST['index'] ?? -1);
            $convForm = bots_conv_form_from_request();
            $convFormTitle = $convFormIndex < 0 ? 'Nouvelle conversation' : 'Modifier la conversation';
        }
    }
}

if ($config !== null) {
    $mapLabels = bots_build_map_labels($config, $jiva ?? null, $login ?? null);

    if ($editBotName !== null && !$postFailedBot && !$showBotForm) {
        foreach ($config['bots'] as $bot) {
            if (($bot['name'] ?? '') === $editBotName) {
                $showBotForm = true;
                $botForm = bots_form_from_bot($bot);
                $botFormTitle = 'Modifier ' . $editBotName;
                break;
            }
        }
    }
    if (isset($_GET['new']) && $_GET['new'] === '1') {
        $showBotForm = true;
        $editBotName = '';
        $botForm = bots_form_default();
        $botFormTitle = 'Nouveau bot';
    }

    if (!$postFailedConv && !isset($_GET['conv_new'])) {
        $convListKey = $convFormKind === 'incarnam' ? 'incarnamConversations' : 'conversations';
        if ($convFormIndex >= 0 && isset($config[$convListKey][$convFormIndex])) {
            $showConvForm = true;
            $convForm = bots_conv_form_from_conv($config[$convListKey][$convFormIndex]);
            $convFormTitle = 'Modifier la conversation ' . ($convForm['id'] ?: ('#' . $convFormIndex));
        }
    }
    if (isset($_GET['conv_new'])) {
        $showConvForm = true;
        $convFormKind = $_GET['conv_new'] === 'incarnam' ? 'incarnam' : 'local';
        $convFormIndex = -1;
        $convForm = bots_conv_default();
        $convFormTitle = 'Nouvelle conversation ' . ($convFormKind === 'incarnam' ? 'Incarnam' : 'locale');
    }
}
?>
<div class="leftside">
    <ol class="breadcrumb">
        <li><a href="?page=index">Accueil</a></li>
        <li><a href="?page=administration">Panel d'administration</a></li>
        <li class="active">Bots Incarnam</li>
    </ol>

    <div class="page-header margin-top-10">
        <h4><i class="fa fa-android"></i> Gestion des bots d'Incarnam
            <small class="text-muted">Le serveur de jeu recharge la configuration automatiquement</small>
        </h4>
    </div>

    <?php if ($config === null): ?>
        <div class="alert alert-danger">
            Impossible de charger la configuration des bots.
            <?php if (!empty($errors)): ?><br><small><?php echo bots_h($errors[0]); ?></small><?php endif; ?>
        </div>
    <?php else: ?>
        <?php foreach ($messages as $message): ?>
            <div class="alert alert-success"><?php echo bots_h($message); ?></div>
        <?php endforeach; ?>
        <?php foreach ($errors as $error): ?>
            <div class="alert alert-danger"><?php echo bots_h($error); ?></div>
        <?php endforeach; ?>

        <?php
        $totalBots = count($config['bots']);
        $enabledBots = 0;
        $travelers = 0;
        $convoys = 0;
        foreach ($config['bots'] as $bot) {
            $isEnabled = !array_key_exists('enabled', $bot) || (bool) $bot['enabled'];
            if ($isEnabled) $enabledBots++;
            if (!empty($bot['traveler'])) {
                $travelers++;
                if (!empty($bot['teleportBack'])) $convoys++;
            }
        }
        $totalConversations = count($config['conversations']) + count($config['incarnamConversations']);
        $mapCount = is_array($config['travelEdges']) ? count($config['travelEdges']) : 0;
        ?>
        <div class="row margin-bottom-15">
            <div class="col-md-3 col-xs-6">
                <div class="section section-default no-border padding-15 text-center">
                    <h2 class="no-margin"><?php echo $totalBots; ?></h2>
                    <small>Bots (<?php echo $enabledBots; ?> actifs)</small>
                </div>
            </div>
            <div class="col-md-3 col-xs-6">
                <div class="section section-default no-border padding-15 text-center">
                    <h2 class="no-margin"><?php echo $travelers; ?></h2>
                    <small>Voyageurs (dont <?php echo $convoys; ?> convois)</small>
                </div>
            </div>
            <div class="col-md-3 col-xs-6">
                <div class="section section-default no-border padding-15 text-center">
                    <h2 class="no-margin"><?php echo $totalConversations; ?></h2>
                    <small>Conversations</small>
                </div>
            </div>
            <div class="col-md-3 col-xs-6">
                <div class="section section-default no-border padding-15 text-center">
                    <h2 class="no-margin"><?php echo $mapCount; ?></h2>
                    <small>Cartes avec transitions</small>
                </div>
            </div>
        </div>

        <ul class="nav nav-tabs">
            <li class="<?php echo $activeTab === 'bots' ? 'active' : ''; ?>"><a href="?page=bots&tab=bots">Bots</a></li>
            <li class="<?php echo $activeTab === 'conversations' ? 'active' : ''; ?>"><a href="?page=bots&tab=conversations">Conversations</a></li>
            <li class="<?php echo $activeTab === 'settings' ? 'active' : ''; ?>"><a href="?page=bots&tab=settings">Phrases &amp; reglages</a></li>
            <li class="<?php echo $activeTab === 'raw' ? 'active' : ''; ?>"><a href="?page=bots&tab=raw">JSON brut</a></li>
            <li class="pull-right">
                <form method="post" action="?page=bots&tab=<?php echo bots_h($activeTab); ?>" style="display:inline;">
                    <input type="hidden" name="csrf" value="<?php echo bots_h($csrf); ?>">
                    <button type="submit" name="action" value="reload_game" class="btn btn-default btn-sm" title="Force le serveur de jeu a relire le fichier">
                        <i class="fa fa-refresh"></i> Forcer le rechargement
                    </button>
                </form>
            </li>
        </ul>
        <div class="tab-content" style="padding-top:15px;">

        <?php if ($activeTab === 'bots'): ?>
            <?php if ($showBotForm): ?>
                <div class="section section-default no-border padding-20 margin-bottom-20">
                    <h4 class="margin-top-0"><?php echo bots_h($botFormTitle); ?></h4>
                    <form method="post" action="?page=bots&tab=bots" id="bot-form">
                        <input type="hidden" name="csrf" value="<?php echo bots_h($csrf); ?>">
                        <input type="hidden" name="action" value="save_bot">
                        <input type="hidden" name="original_name" value="<?php echo bots_h($editBotName ?? ''); ?>">
                        <div class="row">
                            <div class="col-md-4">
                                <div class="form-group">
                                    <label>Nom du bot *</label>
                                    <input type="text" name="name" class="form-control" maxlength="40" required value="<?php echo bots_h($botForm['name']); ?>">
                                </div>
                            </div>
                            <div class="col-md-2">
                                <div class="form-group">
                                    <label>Classe (1-12) *</label>
                                    <input type="number" name="breed" class="form-control" min="1" max="12" required value="<?php echo (int) $botForm['breed']; ?>">
                                </div>
                            </div>
                            <div class="col-md-2">
                                <div class="form-group">
                                    <label>Sexe</label>
                                    <select name="sex" class="form-control">
                                        <option value="1" <?php echo (int) $botForm['sex'] === 1 ? 'selected' : ''; ?>>Masculin</option>
                                        <option value="0" <?php echo (int) $botForm['sex'] === 0 ? 'selected' : ''; ?>>Feminin</option>
                                    </select>
                                </div>
                            </div>
                            <div class="col-md-2">
                                <div class="form-group">
                                    <label>Niveau *</label>
                                    <input type="number" name="level" class="form-control" min="1" max="200" required value="<?php echo (int) $botForm['level']; ?>">
                                </div>
                            </div>
                            <div class="col-md-2">
                                <div class="form-group">
                                    <label>Etat</label>
                                    <div class="checkbox" style="margin-top:5px;">
                                        <label><input type="checkbox" name="enabled" value="1" <?php echo $botForm['enabled'] ? 'checked' : ''; ?>> Actif</label>
                                    </div>
                                </div>
                            </div>
                        </div>
                        <div class="row">
                            <div class="col-md-4">
                                <label>Couleurs (hex 6 caracteres ou -1)</label>
                                <div class="input-group">
                                    <span class="input-group-addon">1</span>
                                    <input type="text" name="color0" class="form-control" value="<?php echo bots_h($botForm['colors'][0]); ?>" placeholder="-1">
                                    <span class="input-group-addon">2</span>
                                    <input type="text" name="color1" class="form-control" value="<?php echo bots_h($botForm['colors'][1]); ?>" placeholder="-1">
                                    <span class="input-group-addon">3</span>
                                    <input type="text" name="color2" class="form-control" value="<?php echo bots_h($botForm['colors'][2]); ?>" placeholder="-1">
                                </div>
                            </div>
                            <div class="col-md-8">
                                <div class="form-group">
                                    <label>Type de deplacement</label><br>
                                    <label class="checkbox-inline"><input type="checkbox" name="traveler" value="1" id="bot-traveler" <?php echo $botForm['traveler'] ? 'checked' : ''; ?>> Bot voyageur (suit une route de cartes)</label>
                                </div>
                            </div>
                        </div>
                        <div class="row" id="bot-static-fields">
                            <div class="col-md-4">
                                <div class="form-group">
                                    <label>Carte (mapId) *</label>
                                    <input type="number" name="mapId" class="form-control" min="1" value="<?php echo (int) $botForm['mapId'] ?: ''; ?>">
                                </div>
                            </div>
                            <div class="col-md-4">
                                <div class="form-group">
                                    <label>Cellule de depart (0 = auto)</label>
                                    <input type="number" name="cell" class="form-control" min="0" value="<?php echo (int) $botForm['cell']; ?>">
                                </div>
                            </div>
                        </div>
                        <div id="bot-traveler-fields">
                            <div class="row">
                                <div class="col-md-8">
                                    <div class="form-group">
                                        <label>Route (identifiants de cartes separes par des virgules) *</label>
                                        <input type="text" name="route" class="form-control" value="<?php echo bots_h($botForm['route']); ?>" placeholder="10286, 10287, 10288">
                                    </div>
                                </div>
                                <div class="col-md-2">
                                    <div class="form-group">
                                        <label>Index de depart</label>
                                        <input type="number" name="start_index" class="form-control" min="0" value="<?php echo (int) $botForm['start_index']; ?>">
                                    </div>
                                </div>
                                <div class="col-md-2">
                                    <div class="form-group">
                                        <label>Cellule de depart</label>
                                        <input type="number" name="cell_traveler" class="form-control" min="0" value="<?php echo (int) $botForm['cell']; ?>">
                                    </div>
                                </div>
                            </div>
                            <div class="row">
                                <div class="col-md-8">
                                    <label class="checkbox-inline"><input type="checkbox" name="teleport_back" value="1" id="bot-teleport-back" <?php echo $botForm['teleport_back'] ? 'checked' : ''; ?>> Convoi avec retour au depart (teleportBack)</label>
                                </div>
                            </div>
                            <div class="row margin-top-10" id="bot-convoy-fields">
                                <div class="col-md-3">
                                    <div class="form-group">
                                        <label>Cellule de retour</label>
                                        <input type="number" name="return_cell" class="form-control" min="0" value="<?php echo (int) $botForm['return_cell']; ?>">
                                    </div>
                                </div>
                                <div class="col-md-3">
                                    <div class="form-group">
                                        <label>Pause min (ms)</label>
                                        <input type="number" name="dwell_min" class="form-control" min="0" value="<?php echo (int) $botForm['dwell_min']; ?>">
                                    </div>
                                </div>
                                <div class="col-md-3">
                                    <div class="form-group">
                                        <label>Pause max (ms)</label>
                                        <input type="number" name="dwell_max" class="form-control" min="0" value="<?php echo (int) $botForm['dwell_max']; ?>">
                                    </div>
                                </div>
                            </div>
                        </div>
                        <div class="row">
                            <div class="col-md-6">
                                <div class="form-group">
                                    <label>Phrases du bot (une par ligne, vide = phrases globales)</label>
                                    <textarea name="phrases" class="form-control" rows="6"><?php echo bots_h($botForm['phrases']); ?></textarea>
                                </div>
                            </div>
                            <div class="col-md-6">
                                <div class="form-group">
                                    <label>Salutations du bot (une par ligne, vide = globales)</label>
                                    <textarea name="greetings" class="form-control" rows="6"><?php echo bots_h($botForm['greetings']); ?></textarea>
                                </div>
                            </div>
                        </div>
                        <button type="submit" class="btn btn-success"><i class="fa fa-save"></i> Enregistrer le bot</button>
                        <a href="?page=bots&tab=bots" class="btn btn-default">Annuler</a>
                    </form>
                </div>
                <script>
                (function () {
                    var traveler = document.getElementById('bot-traveler');
                    var teleport = document.getElementById('bot-teleport-back');
                    var staticFields = document.getElementById('bot-static-fields');
                    var travFields = document.getElementById('bot-traveler-fields');
                    var convoyFields = document.getElementById('bot-convoy-fields');
                    function refresh() {
                        var isTrav = traveler.checked;
                        staticFields.style.display = isTrav ? 'none' : '';
                        travFields.style.display = isTrav ? '' : 'none';
                        convoyFields.style.display = (isTrav && teleport.checked) ? '' : 'none';
                    }
                    traveler.addEventListener('change', refresh);
                    teleport.addEventListener('change', refresh);
                    refresh();
                })();
                </script>
            <?php endif; ?>

            <div class="section section-default no-border padding-15">
                <div class="row margin-bottom-10">
                    <div class="col-md-6">
                        <a href="?page=bots&tab=bots&new=1" class="btn btn-primary"><i class="fa fa-plus"></i> Nouveau bot</a>
                    </div>
                    <div class="col-md-6">
                        <input type="text" id="bot-search" class="form-control" placeholder="Rechercher par nom, carte, type...">
                    </div>
                </div>
                <div class="table-responsive">
                    <table class="table table-striped table-hover" id="bots-table">
                        <thead>
                        <tr>
                            <th>Nom</th>
                            <th>Etat</th>
                            <th>Type</th>
                            <th>Position / Route</th>
                            <th>Infos</th>
                            <th>Phrases</th>
                            <th>Actions</th>
                        </tr>
                        </thead>
                        <tbody>
                        <?php foreach ($config['bots'] as $bot):
                            $botName = (string) ($bot['name'] ?? '');
                            $isEnabled = !array_key_exists('enabled', $bot) || (bool) $bot['enabled'];
                            $isTraveler = !empty($bot['traveler']);
                            $routeText = '';
                            if ($isTraveler) {
                                $routeLabels = [];
                                foreach (($bot['route'] ?? []) as $routeMap) {
                                    $routeLabels[] = bots_map_label($routeMap, $mapLabels);
                                }
                                $routeText = implode(' → ', $routeLabels);
                            } else {
                                $routeText = bots_map_label($bot['mapId'] ?? 0, $mapLabels);
                            }
                            $typeLabel = !$isTraveler ? 'Statique' : (!empty($bot['teleportBack']) ? 'Convoi Astrub' : 'Voyageur');
                            $searchText = strtolower($botName . ' ' . $routeText . ' ' . $typeLabel . ' #' . (int) ($bot['mapId'] ?? 0));
                            $colors = is_array($bot['colors'] ?? null) ? $bot['colors'] : [];
                            ?>
                            <tr data-search="<?php echo bots_h($searchText); ?>">
                                <td>
                                    <strong><?php echo bots_h($botName); ?></strong>
                                    <div>
                                        <?php foreach ($colors as $color): ?>
                                            <?php if (preg_match('/^[0-9a-fA-F]{6}$/', (string) $color)): ?>
                                                <span style="display:inline-block;width:12px;height:12px;border:1px solid #ccc;background:#<?php echo bots_h($color); ?>;" title="#<?php echo bots_h($color); ?>"></span>
                                            <?php endif; ?>
                                        <?php endforeach; ?>
                                    </div>
                                </td>
                                <td>
                                    <?php if ($isEnabled): ?>
                                        <span class="label label-success">Actif</span>
                                    <?php else: ?>
                                        <span class="label label-default">Inactif</span>
                                    <?php endif; ?>
                                </td>
                                <td><?php echo bots_h($typeLabel); ?></td>
                                <td><?php echo bots_h($routeText); ?></td>
                                <td>
                                    Niv. <?php echo (int) ($bot['level'] ?? 1); ?>,
                                    classe <?php echo (int) ($bot['breed'] ?? 1); ?>,
                                    <?php echo ((int) ($bot['sex'] ?? 0)) === 1 ? 'M' : 'F'; ?>
                                </td>
                                <td>
                                    <?php echo count(is_array($bot['phrases'] ?? null) ? $bot['phrases'] : []); ?>
                                    <?php if (empty($bot['phrases'])): ?><small class="text-muted">(globales)</small><?php endif; ?>
                                </td>
                                <td style="white-space:nowrap;">
                                    <a href="?page=bots&tab=bots&edit=<?php echo urlencode($botName); ?>" class="btn btn-info btn-outline btn-xs" title="Modifier"><i class="ion-edit"></i></a>
                                    <form method="post" action="?page=bots&tab=bots" style="display:inline;">
                                        <input type="hidden" name="csrf" value="<?php echo bots_h($csrf); ?>">
                                        <input type="hidden" name="name" value="<?php echo bots_h($botName); ?>">
                                        <button type="submit" name="action" value="toggle_bot" class="btn btn-warning btn-outline btn-xs" title="<?php echo $isEnabled ? 'Desactiver' : 'Activer'; ?>">
                                            <i class="fa <?php echo $isEnabled ? 'fa-pause' : 'fa-play'; ?>"></i>
                                        </button>
                                    </form>
                                    <form method="post" action="?page=bots&tab=bots" style="display:inline;" onsubmit="return confirm('Supprimer definitivement ce bot ?');">
                                        <input type="hidden" name="csrf" value="<?php echo bots_h($csrf); ?>">
                                        <input type="hidden" name="name" value="<?php echo bots_h($botName); ?>">
                                        <button type="submit" name="action" value="delete_bot" class="btn btn-danger btn-outline btn-xs" title="Supprimer"><i class="ion-trash-b"></i></button>
                                    </form>
                                </td>
                            </tr>
                        <?php endforeach; ?>
                        </tbody>
                    </table>
                </div>
                <script>
                (function () {
                    var input = document.getElementById('bot-search');
                    var rows = document.querySelectorAll('#bots-table tbody tr');
                    input.addEventListener('input', function () {
                        var q = input.value.toLowerCase().trim();
                        for (var i = 0; i < rows.length; i++) {
                            rows[i].style.display = (q === '' || rows[i].getAttribute('data-search').indexOf(q) !== -1) ? '' : 'none';
                        }
                    });
                })();
                </script>
            </div>

        <?php elseif ($activeTab === 'conversations'): ?>
            <?php if ($showConvForm): ?>
                <div class="section section-default no-border padding-20 margin-bottom-20">
                    <h4 class="margin-top-0"><?php echo bots_h($convFormTitle); ?></h4>
                    <form method="post" action="?page=bots&tab=conversations">
                        <input type="hidden" name="csrf" value="<?php echo bots_h($csrf); ?>">
                        <input type="hidden" name="action" value="save_conversation">
                        <input type="hidden" name="kind" value="<?php echo bots_h($convFormKind); ?>">
                        <input type="hidden" name="index" value="<?php echo (int) $convFormIndex; ?>">
                        <div class="row">
                            <div class="col-md-4">
                                <div class="form-group">
                                    <label>Identifiant *</label>
                                    <input type="text" name="id" class="form-control" required pattern="[A-Za-z0-9_-]+" value="<?php echo bots_h($convForm['id']); ?>" placeholder="ex: discussion-marche">
                                </div>
                            </div>
                            <div class="col-md-2">
                                <div class="form-group">
                                    <label>Cooldown (secondes)</label>
                                    <input type="number" name="cooldown" class="form-control" min="20" value="<?php echo (int) $convForm['cooldown']; ?>">
                                </div>
                            </div>
                            <?php if ($convFormKind === 'local'): ?>
                                <div class="col-md-3">
                                    <div class="form-group">
                                        <label>Carte (0 = carte du casting)</label>
                                        <input type="number" name="mapId" class="form-control" min="0" value="<?php echo (int) $convForm['mapId']; ?>">
                                    </div>
                                </div>
                            <?php endif; ?>
                            <div class="col-md-3">
                                <div class="form-group">
                                    <label>Etat</label><br>
                                    <label class="checkbox-inline"><input type="checkbox" name="enabled" value="1" <?php echo $convForm['enabled'] ? 'checked' : ''; ?>> Active</label>
                                </div>
                            </div>
                        </div>
                        <div class="form-group">
                            <label>Casting (noms des bots separes par des virgules) *</label>
                            <input type="text" name="cast" class="form-control" required value="<?php echo bots_h($convForm['cast']); ?>" placeholder="Toto, Picsou, Chouquette">
                        </div>
                        <div class="form-group">
                            <label>Repliques (une par ligne, format <code>Personnage | delai_ms | texte</code>, delai optionnel = 2400ms) *</label>
                            <textarea name="lines_text" class="form-control" rows="10" required placeholder="Toto|0|Salut !&#10;Picsou|2600|Salut Toto !"><?php echo bots_h($convForm['lines_text']); ?></textarea>
                        </div>
                        <button type="submit" class="btn btn-success"><i class="fa fa-save"></i> Enregistrer la conversation</button>
                        <a href="?page=bots&tab=conversations" class="btn btn-default">Annuler</a>
                    </form>
                </div>
            <?php endif; ?>

            <?php foreach ([
                'local' => ['key' => 'conversations', 'title' => 'Conversations locales (chat de carte)', 'new_label' => 'Nouvelle conversation locale'],
                'incarnam' => ['key' => 'incarnamConversations', 'title' => 'Conversations Incarnam (canal ^)', 'new_label' => 'Nouvelle conversation Incarnam'],
            ] as $kind => $meta):
                $conversations = $config[$meta['key']];
                ?>
                <div class="section section-default no-border padding-15 margin-bottom-20">
                    <div class="row margin-bottom-10">
                        <div class="col-md-6"><h4 class="margin-top-0"><?php echo bots_h($meta['title']); ?> <small>(<?php echo count($conversations); ?>)</small></h4></div>
                        <div class="col-md-6 text-right">
                            <a href="?page=bots&tab=conversations&conv_new=<?php echo $kind; ?>" class="btn btn-primary btn-sm"><i class="fa fa-plus"></i> <?php echo bots_h($meta['new_label']); ?></a>
                        </div>
                    </div>
                    <div class="table-responsive">
                        <table class="table table-striped">
                            <thead><tr><th>ID</th><th>Etat</th><th>Casting</th><th>Carte</th><th>Repliques</th><th>Cooldown</th><th>Actions</th></tr></thead>
                            <tbody>
                            <?php if (empty($conversations)): ?>
                                <tr><td colspan="7" class="text-center text-muted">Aucune conversation.</td></tr>
                            <?php endif; ?>
                            <?php foreach ($conversations as $index => $conv):
                                $isEnabled = !array_key_exists('enabled', $conv) || (bool) $conv['enabled'];
                                ?>
                                <tr>
                                    <td><strong><?php echo bots_h($conv['id'] ?? ''); ?></strong></td>
                                    <td>
                                        <?php if ($isEnabled): ?><span class="label label-success">Active</span>
                                        <?php else: ?><span class="label label-default">Inactive</span><?php endif; ?>
                                    </td>
                                    <td><?php echo bots_h(implode(', ', is_array($conv['cast'] ?? null) ? $conv['cast'] : [])); ?></td>
                                    <td>
                                        <?php if ($kind === 'incarnam'): ?>
                                            <span class="text-muted">Canal global</span>
                                        <?php elseif (!empty($conv['mapId'])): ?>
                                            <?php echo bots_h(bots_map_label($conv['mapId'], $mapLabels)); ?>
                                        <?php else: ?>
                                            <span class="text-muted">Carte du casting</span>
                                        <?php endif; ?>
                                    </td>
                                    <td><?php echo count(is_array($conv['lines'] ?? null) ? $conv['lines'] : []); ?></td>
                                    <td><?php echo (int) ($conv['cooldownSeconds'] ?? 120); ?> s</td>
                                    <td style="white-space:nowrap;">
                                        <a href="?page=bots&tab=conversations&conv_kind=<?php echo $kind; ?>&conv_index=<?php echo (int) $index; ?>" class="btn btn-info btn-outline btn-xs" title="Modifier"><i class="ion-edit"></i></a>
                                        <form method="post" action="?page=bots&tab=conversations" style="display:inline;">
                                            <input type="hidden" name="csrf" value="<?php echo bots_h($csrf); ?>">
                                            <input type="hidden" name="kind" value="<?php echo $kind; ?>">
                                            <input type="hidden" name="index" value="<?php echo (int) $index; ?>">
                                            <button type="submit" name="action" value="toggle_conversation" class="btn btn-warning btn-outline btn-xs" title="<?php echo $isEnabled ? 'Desactiver' : 'Activer'; ?>">
                                                <i class="fa <?php echo $isEnabled ? 'fa-pause' : 'fa-play'; ?>"></i>
                                            </button>
                                        </form>
                                        <form method="post" action="?page=bots&tab=conversations" style="display:inline;" onsubmit="return confirm('Supprimer cette conversation ?');">
                                            <input type="hidden" name="csrf" value="<?php echo bots_h($csrf); ?>">
                                            <input type="hidden" name="kind" value="<?php echo $kind; ?>">
                                            <input type="hidden" name="index" value="<?php echo (int) $index; ?>">
                                            <button type="submit" name="action" value="delete_conversation" class="btn btn-danger btn-outline btn-xs" title="Supprimer"><i class="ion-trash-b"></i></button>
                                        </form>
                                    </td>
                                </tr>
                            <?php endforeach; ?>
                            </tbody>
                        </table>
                    </div>
                </div>
            <?php endforeach; ?>

        <?php elseif ($activeTab === 'settings'): ?>
            <div class="section section-default no-border padding-20">
                <form method="post" action="?page=bots&tab=settings">
                    <input type="hidden" name="csrf" value="<?php echo bots_h($csrf); ?>">
                    <input type="hidden" name="action" value="save_settings">
                    <div class="form-group" style="max-width:300px;">
                        <label>Delai anti-repetition des salutations (minutes)</label>
                        <input type="number" name="greetingCooldownMinutes" class="form-control" min="0" max="1440" value="<?php echo (int) ($config['greetingCooldownMinutes'] ?? 10); ?>">
                    </div>
                    <div class="row">
                        <div class="col-md-4">
                            <div class="form-group">
                                <label>Phrases globales (chat de carte) - une par ligne</label>
                                <textarea name="phrases" class="form-control" rows="12"><?php echo bots_h(implode("\n", $config['phrases'])); ?></textarea>
                            </div>
                        </div>
                        <div class="col-md-4">
                            <div class="form-group">
                                <label>Messages canal Incarnam (^) - un par ligne</label>
                                <textarea name="incarnamMessages" class="form-control" rows="12"><?php echo bots_h(implode("\n", $config['incarnamMessages'])); ?></textarea>
                            </div>
                        </div>
                        <div class="col-md-4">
                            <div class="form-group">
                                <label>Salutations (utiliser <code>#name</code>) - une par ligne</label>
                                <textarea name="greetings" class="form-control" rows="12"><?php echo bots_h(implode("\n", $config['greetings'])); ?></textarea>
                            </div>
                        </div>
                    </div>
                    <button type="submit" class="btn btn-success"><i class="fa fa-save"></i> Enregistrer les reglages</button>
                </form>
            </div>

        <?php elseif ($activeTab === 'raw'): ?>
            <div class="section section-default no-border padding-20">
                <div class="alert alert-warning">
                    Modification avancee du fichier <code>bots.json</code>. Le JSON est valide avant ecriture et sauvegarde automatiquement l'ancienne version dans <code>bots.json.bak</code>.
                </div>
                <form method="post" action="?page=bots&tab=raw">
                    <input type="hidden" name="csrf" value="<?php echo bots_h($csrf); ?>">
                    <input type="hidden" name="action" value="raw_save">
                    <div class="form-group">
                        <textarea name="raw_json" class="form-control" rows="28" style="font-family:monospace;font-size:12px;"><?php echo bots_h(json_encode($config, JSON_PRETTY_PRINT | JSON_UNESCAPED_UNICODE | JSON_UNESCAPED_SLASHES)); ?></textarea>
                    </div>
                    <button type="submit" class="btn btn-success"><i class="fa fa-save"></i> Enregistrer le JSON</button>
                </form>
            </div>
        <?php endif; ?>

        </div>
    <?php endif; ?>
</div>
