# Contribuer — branches, CI/CD et releases

## Branches

| Branche | Rôle | Source des merges |
|---|---|---|
| `main` | Production stable, protégée | PR depuis `develop` (ou `hotfix/*`) |
| `develop` | Intégration, protégée | PR depuis `feature/*` ou `fix/*` |
| `feature/<sujet>` | Nouvelle fonctionnalité | Créée depuis `develop` |
| `fix/<sujet>` | Correction de bug | Créée depuis `develop` |
| `hotfix/<sujet>` | Correction urgente en production | Créée depuis `main`, mergée dans `main` puis `develop` |

### Cycle de développement

```bash
git checkout develop
git pull origin develop
git checkout -b feature/ma-fonctionnalite
# ... commits ...
git push -u origin feature/ma-fonctionnalite
# Ouvrir une Pull Request vers develop sur GitHub
```

- Travailler **toujours** sur une branche dédiée, jamais directement sur `main` ou `develop`.
- Toute modification passe par une Pull Request avec la CI verte.
- Une PR vers `main` ne doit contenir que du code déjà validé sur `develop`.

### Release

```bash
git checkout main
git pull origin main
git tag -a v1.2.0 -m "Release v1.2.0"
git push origin v1.2.0
```

Le push d'un tag `v*` déclenche la CI et publie les images Docker avec les tags semver
(`1.2.0`, `1.2`, `sha-xxxxxxx`) sur GHCR. Ne pas créer de tag via un workflow
(`GITHUB_TOKEN` ne relance pas d'autre workflow) : pousser le tag depuis un poste ou
créer une Release GitHub pointant sur un tag existant.

## CI (`.github/workflows/ci.yml`)

Déclenchée sur PR vers `main`/`develop`, sur push vers `main`/`develop` et sur les tags `v*` :

| Job | Vérifie |
|---|---|
| `Tests dofus-poto` | `npm ci && npm test` (Node 22) dans `dofus-poto/` |
| `Validation compose` | `docker compose config` (fichier de base et variante `-f docker-compose.prod.yml`) |
| `Build jar du serveur de jeu` | `gradle jar --no-daemon` (Java 21 / Gradle 8.5) dans `starloco-game-custom/` |
| `Build image (<service>)` | Build des images Docker `login`, `game`, `web`, `zaap`, `dofus-poto` (le jar custom est réinjecté dans `starloco-docker/game/game-custom.jar`) |

## CD — publication des images

- Push sur `develop` → images taguées `develop` + `sha-xxxxxxx`.
- Push sur `main` → images taguées `latest` + `sha-xxxxxxx`.
- Push d'un tag `vX.Y.Z` → images taguées `X.Y.Z`, `X.Y` + `sha-xxxxxxx`.
- Les PR ne poussent aucune image (build uniquement, avec cache GitHub Actions).
- Registre : GHCR, `ghcr.io/hugodujour/dofus-poto-<service>` (minuscules).
  Aucun secret manuel n'est requis : `GITHUB_TOKEN` est utilisé (`packages: write`).
  Les paquets GHCR créés sont privés par défaut ; pour les rendre publics, changer leur
  visibilité dans les réglages du paquet GitHub.

## Vérifications locales avant de pousser

```bash
# Tests du panneau d'admin
cd dofus-poto && npm ci && npm test

# Validation de la configuration Docker
cd starloco-docker && docker compose config --quiet

# Rebuild du jar custom (voir README racine pour le détail)
cd starloco-game-custom && gradle jar --no-daemon
```

## Protection des branches

Voir `.github/BRANCH_PROTECTION.md` pour appliquer les règles (PR obligatoire, checks
obligatoires, pas de force-push) sur `main` et `develop`.
