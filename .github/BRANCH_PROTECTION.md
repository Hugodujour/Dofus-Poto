# Protection des branches `main` et `develop`

À appliquer une fois après la création du dépôt (nécessite un accès administrateur).
Les noms des checks obligatoires sont ceux des jobs de `.github/workflows/ci.yml` :

- `Tests dofus-poto`
- `Validation compose`
- `Build jar du serveur de jeu`
- `Build image (login)`
- `Build image (game)`
- `Build image (web)`
- `Build image (zaap)`
- `Build image (dofus-poto)`

## Option A — via `gh` CLI (recommandé)

```bash
# S'authentifier si besoin : gh auth login
REPO="Hugodujour/Dofus-Poto"

for BRANCH in main develop; do
  gh api --method PUT "repos/${REPO}/branches/${BRANCH}/protection" --input - <<'JSON'
{
  "required_status_checks": {
    "strict": true,
    "contexts": [
      "Tests dofus-poto",
      "Validation compose",
      "Build jar du serveur de jeu",
      "Build image (login)",
      "Build image (game)",
      "Build image (web)",
      "Build image (zaap)",
      "Build image (dofus-poto)"
    ]
  },
  "enforce_admins": false,
  "required_pull_request_reviews": {
    "required_approving_review_count": 0,
    "dismiss_stale_reviews": true
  },
  "restrictions": null,
  "allow_force_pushes": false,
  "allow_deletions": false,
  "required_linear_history": true
}
JSON
done
```

## Option B — via `curl` et un token GitHub

Créer un token (classic ou fine-grained avec droit `Administration: read/write` sur le dépôt),
puis :

```bash
export GITHUB_TOKEN="ghp_..."   # ne pas committer ce token
REPO="Hugodujour/Dofus-Poto"

for BRANCH in main develop; do
  curl -fsS -X PUT \
    -H "Authorization: Bearer ${GITHUB_TOKEN}" \
    -H "Accept: application/vnd.github+json" \
    -H "X-GitHub-Api-Version: 2022-11-28" \
    "https://api.github.com/repos/${REPO}/branches/${BRANCH}/protection" \
    -d '{
      "required_status_checks": {
        "strict": true,
        "contexts": [
          "Tests dofus-poto",
          "Validation compose",
          "Build jar du serveur de jeu",
          "Build image (login)",
          "Build image (game)",
          "Build image (web)",
          "Build image (zaap)",
          "Build image (dofus-poto)"
        ]
      },
      "enforce_admins": false,
      "required_pull_request_reviews": {
        "required_approving_review_count": 0,
        "dismiss_stale_reviews": true
      },
      "restrictions": null,
      "allow_force_pushes": false,
      "allow_deletions": false,
      "required_linear_history": true
    }'
done
```

## Vérifier / ajuster

- Vérifier : `gh api repos/Hugodujour/Dofus-Poto/branches/main/protection`
  (ou l'ouvrir dans GitHub → Settings → Branches).
- Si `required_approving_review_count: 0` est refusé par ton compte/plan, utiliser
  plutôt les **Rulesets** dans GitHub (Settings → Rules → New ruleset) avec la règle
  « Require a pull request before merging » (0 approbation) et « Require status checks
  to pass » avec la liste ci-dessus, puis activer le ruleset sur `main` et `develop`.
- `enforce_admins: false` laisse l'administrateur (compte principal) contourner les règles
  en cas d'urgence ; passer à `true` pour verrouiller tout le monde.
