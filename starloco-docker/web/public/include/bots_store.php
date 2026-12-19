<?php
/**
 * Acces en lecture/ecriture a la configuration des bots d'Incarnam.
 *
 * Le fichier est partage avec le serveur de jeu :
 * - dans Docker : BOTS_CONFIG_PATH=/var/www/bot/bots.json
 * - en local : starloco-docker/bot/bots.json
 *
 * Le serveur de jeu surveille le fichier et se recharge automatiquement
 * des que son contenu change.
 */
class BotsStore
{
    public static function configPath(): string
    {
        $candidates = [];
        $envPath = getenv('BOTS_CONFIG_PATH');
        if ($envPath !== false && $envPath !== '') {
            $candidates[] = $envPath;
        }
        // Les workers php-fpm peuvent ne pas heriter des variables d'environnement.
        $candidates[] = '/var/www/bot/bots.json';
        $candidates[] = dirname(__DIR__, 3) . DIRECTORY_SEPARATOR . 'bot' . DIRECTORY_SEPARATOR . 'bots.json';
        foreach ($candidates as $candidate) {
            if (is_file($candidate)) {
                return $candidate;
            }
        }
        return $candidates[0];
    }

    /**
     * @return array<string, mixed>
     */
    public static function load(?string $path = null): array
    {
        $path = $path ?: self::configPath();
        if (!is_file($path)) {
            throw new RuntimeException('Fichier de configuration introuvable : ' . $path);
        }
        $raw = file_get_contents($path);
        if ($raw === false) {
            throw new RuntimeException('Impossible de lire : ' . $path);
        }
        try {
            $data = json_decode($raw, true, 512, JSON_THROW_ON_ERROR);
        } catch (JsonException $e) {
            throw new RuntimeException('JSON invalide dans ' . $path . ' : ' . $e->getMessage(), 0, $e);
        }
        if (!is_array($data)) {
            throw new RuntimeException('La racine du fichier de configuration doit etre un objet JSON.');
        }
        $data += self::defaults();
        $data['bots'] = is_array($data['bots'] ?? null) ? array_values($data['bots']) : [];
        $data['conversations'] = is_array($data['conversations'] ?? null) ? array_values($data['conversations']) : [];
        $data['incarnamConversations'] = is_array($data['incarnamConversations'] ?? null) ? array_values($data['incarnamConversations']) : [];
        $data['phrases'] = is_array($data['phrases'] ?? null) ? array_values($data['phrases']) : [];
        $data['incarnamMessages'] = is_array($data['incarnamMessages'] ?? null) ? array_values($data['incarnamMessages']) : [];
        $data['greetings'] = is_array($data['greetings'] ?? null) ? array_values($data['greetings']) : [];
        $travelEdges = $data['travelEdges'] ?? null;
        $data['travelEdges'] = (is_array($travelEdges) && !empty($travelEdges)) ? $travelEdges : new stdClass();
        return $data;
    }

    /**
     * @param array<string, mixed> $data
     */
    public static function save(array $data, ?string $path = null): void
    {
        $path = $path ?: self::configPath();
        $dir = dirname($path);
        if (!is_dir($dir)) {
            throw new RuntimeException('Repertoire introuvable : ' . $dir);
        }
        if (!is_writable($dir)) {
            throw new RuntimeException('Repertoire non inscriptible par le serveur web : ' . $dir);
        }

        $data['updatedAt'] = (int) round(microtime(true) * 1000);
        if (!isset($data['travelEdges']) || (!is_array($data['travelEdges']) && !($data['travelEdges'] instanceof stdClass))) {
            $data['travelEdges'] = new stdClass();
        } elseif (is_array($data['travelEdges']) && empty($data['travelEdges'])) {
            $data['travelEdges'] = new stdClass();
        }
        try {
            $json = json_encode($data, JSON_PRETTY_PRINT | JSON_UNESCAPED_UNICODE | JSON_UNESCAPED_SLASHES | JSON_THROW_ON_ERROR);
        } catch (JsonException $e) {
            throw new RuntimeException('Impossible de serialiser la configuration : ' . $e->getMessage(), 0, $e);
        }
        $json .= "\n";

        if (is_file($path)) {
            @copy($path, $path . '.bak');
            @chmod($path . '.bak', 0644);
        }

        $tmp = $path . '.tmp.' . getmypid() . '.' . bin2hex(random_bytes(4));
        if (file_put_contents($tmp, $json, LOCK_EX) === false) {
            throw new RuntimeException('Impossible d\'ecrire le fichier temporaire : ' . $tmp);
        }
        @chmod($tmp, 0644);
        if (!@rename($tmp, $path)) {
            // Certains montages Windows refusent le rename : on retombe sur une ecriture directe.
            $ok = file_put_contents($path, $json, LOCK_EX);
            @unlink($tmp);
            if ($ok === false) {
                throw new RuntimeException('Impossible d\'ecrire la configuration : ' . $path);
            }
        }
        @chmod($path, 0644);
    }

    /**
     * @return array<string, mixed>
     */
    private static function defaults(): array
    {
        return [
            'greetingCooldownMinutes' => 10,
            'greetings' => [],
            'phrases' => [],
            'incarnamMessages' => [],
            'bots' => [],
            'conversations' => [],
            'incarnamConversations' => [],
            'travelEdges' => new stdClass(),
        ];
    }
}
