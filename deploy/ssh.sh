#!/usr/bin/env bash
set -euo pipefail

: "${DEPLOY_HOST:?Set DEPLOY_HOST}" "${DEPLOY_USER:?Set DEPLOY_USER}"
: "${DEPLOY_SSH_KEY:?Set DEPLOY_SSH_KEY}" "${DEPLOY_KNOWN_HOSTS:?Set DEPLOY_KNOWN_HOSTS}"
: "${APPLICATION_IMAGE:?Missing Application image}" "${SCRAPPER_IMAGE:?Missing Scrapper image}"
: "${DB_PASSWORD:?Set DB_PASSWORD}" "${PASSWORD_PEPPER:?Set PASSWORD_PEPPER}"
: "${JWT_SECRET:?Set JWT_SECRET}" "${INTERNAL_API_TOKEN:?Set INTERNAL_API_TOKEN}"
[[ "$DEPLOY_USER" =~ ^[a-z_][a-z0-9_-]*$ && "$DEPLOY_HOST" =~ ^[a-zA-Z0-9][a-zA-Z0-9.-]*$ ]]
[[ -z "$LINKTRACKER_DOMAIN" || "$LINKTRACKER_DOMAIN" =~ ^[a-zA-Z0-9][a-zA-Z0-9.-]*\.[a-zA-Z0-9]+$ ]]
[[ "$GITHUB_SHA" =~ ^[0-9a-f]{40}$ && "$GITHUB_RUN_ID" =~ ^[0-9]+$ && "$GITHUB_RUN_ATTEMPT" =~ ^[0-9]+$ ]]
export RELEASE_ID="$GITHUB_SHA-$GITHUB_RUN_ID-$GITHUB_RUN_ATTEMPT" REGISTRY_USER="$GITHUB_ACTOR"
export LINKTRACKER_BIND_ADDRESS=127.0.0.1
export GITHUB_TOKEN="$PROVIDER_GITHUB_TOKEN"

umask 077
ssh_files=$(mktemp -d)
trap 'rm -rf "$ssh_files"' EXIT
printf '%s\n' "$DEPLOY_SSH_KEY" > "$ssh_files/id"
printf '%s\n' "$DEPLOY_KNOWN_HOSTS" > "$ssh_files/known_hosts"
ssh_command=(ssh -T -o BatchMode=yes -o ConnectTimeout=10 -o IdentitiesOnly=yes
    -o StrictHostKeyChecking=yes -o "UserKnownHostsFile=$ssh_files/known_hosts"
    -i "$ssh_files/id" "$DEPLOY_USER@$DEPLOY_HOST")

"${ssh_command[@]}" 'docker info >/dev/null && docker compose version'
COPYFILE_DISABLE=1 tar -czf - docker-compose.yaml deploy/images.yaml deploy/https.yaml \
    nginx/default.conf deploy/nginx/default.conf.template |
    "${ssh_command[@]}" "set -eu; release=\$HOME/linktracker/releases/$RELEASE_ID; umask 077; mkdir -p \"\$release\"; tar -xzf - -C \"\$release\""

{
    for key in RELEASE_ID LINKTRACKER_BIND_ADDRESS LINKTRACKER_PORT LINKTRACKER_DOMAIN APPLICATION_IMAGE SCRAPPER_IMAGE \
        DB_PASSWORD PASSWORD_PEPPER JWT_SECRET INTERNAL_API_TOKEN TELEGRAM_BOT_TOKEN \
        TELEGRAM_BOT_USERNAME GITHUB_TOKEN GITLAB_TOKEN STACKEXCHANGE_KEY REGISTRY_USER REGISTRY_TOKEN; do
        printf 'export %s=%q\n' "$key" "${!key}"
    done
    cat <<'REMOTE'
set -euo pipefail
cd "$HOME/linktracker/releases/$RELEASE_ID"
umask 077
docker_config=$(mktemp -d)
export DOCKER_CONFIG="$docker_config"
trap 'rm -rf "$docker_config"' EXIT
printf '%s' "$REGISTRY_TOKEN" | docker login ghcr.io -u "$REGISTRY_USER" --password-stdin
unset REGISTRY_TOKEN REGISTRY_USER

compose=(docker compose --env-file /dev/null -p linktracker -f docker-compose.yaml -f deploy/images.yaml)
if [[ -n "$LINKTRACKER_DOMAIN" ]]; then
    compose+=(-f deploy/https.yaml)
fi
"${compose[@]}" config --quiet
"${compose[@]}" pull --policy missing
"${compose[@]}" up -d --no-build --pull never --wait --wait-timeout 180
"${compose[@]}" ps
REMOTE
} | "${ssh_command[@]}" 'bash -es'

if [[ -n "$LINKTRACKER_DOMAIN" ]]; then
    curl --fail --silent --show-error --retry 5 --retry-all-errors --max-time 10 "https://$LINKTRACKER_DOMAIN/" >/dev/null
fi
