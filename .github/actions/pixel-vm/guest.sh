#!/bin/bash
set -euo pipefail
umask 077
export ALPHA_ELIZA_DIR=/srv/eliza
cd /srv/alpha
case "$1" in
  prepare)
    [[ "$2" =~ ^[0-9a-f]{40}$ ]]
    git -c core.hooksPath=/dev/null reset --hard "$2"
    test "$(git rev-parse HEAD)" = "$2"
    test "$(git -C /srv/eliza rev-parse HEAD)" = "$(jq -er .commit eliza.lock.json)"
    test "$(node -p process.versions.node)" = "$(cat .nvmrc)"
    test "pnpm@$(pnpm --version)" = "$(jq -er .packageManager package.json)"
    ln -s /srv/eliza .eliza
    pnpm install --offline --frozen-lockfile --ignore-scripts --store-dir /srv/pnpm-store
    node packages/eliza-harness/src/cli.ts --ready
    pnpm gen
    pnpm --filter @repo/deployment build
    pnpm --filter @repo/eliza-harness build
    pnpm --filter @repo/cloud exec vibelang -p tsconfig.build.json
    ;;
  build)
    test "$(git rev-parse HEAD)" = "$2"
    if [[ -d /opt/alpha-abfs/bin ]]; then
      export PATH="/opt/alpha-abfs/bin:$PATH"
    fi
    pnpm cli pixel-release build --delivery /srv/alpha-release/input.json --commit "$2" --run "$3" --attempt "$4" --purpose "${5:-release}" "${@:6}" --json
    ;;
  sign|historical|field)
    test "$(git rev-parse HEAD)" = "$(jq -er .toolCommit /srv/alpha-release/signer.json)"
    test "$(git -C /srv/eliza rev-parse HEAD)" = "$(jq -er .commit eliza.lock.json)"
    ulimit -c 0
    swapoff -a
    sysctl -qw kernel.core_pattern=core
    test "$(stat -f -c %T /dev/shm)" = tmpfs
    if [[ "$1" != sign ]]; then
      exec node packages/cli/src/main.ts pixel-release "$1" --signer-provenance /srv/alpha-release/signer.json --commit "$2" --run "$3" --attempt "$4" --job-attempt "$5" --json
    fi
    exec node packages/cli/src/main.ts pixel-release sign --build /srv/alpha-release/input.json \
      --signer-provenance /srv/alpha-release/signer.json --commit "$2" --controller-commit "$8" --run "$3" --attempt "$4" --job-attempt "${9:-$4}" --build-sha256 "$5" --launcher-sha256 "$6" --purpose "${7:-release}" --json
    ;;
  *) exit 2 ;;
esac
