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
    pnpm cli pixel-release build --delivery /srv/alpha-release/input.json --commit "$2" --run "$3" --attempt "$4" --json
    ;;
  sign)
    ulimit -c 0
    swapoff -a
    sysctl -qw kernel.core_pattern=core
    test "$(stat -f -c %T /dev/shm)" = tmpfs
    exec node --input-type=module -e '
      import { readFileSync } from "node:fs";
      import { spawnSync } from "node:child_process";
      const names = ["ALPHA_APP_RELEASE_KEYSTORE_B64","ALPHA_APP_RELEASE_KEYSTORE_PASSWORD","ALPHA_OS_RELEASE_KEYS_PART1_B64","ALPHA_OS_RELEASE_KEYS_PART2_B64","ALPHA_OS_RELEASE_KEYS_PASSPHRASE"];
      const packet = JSON.parse(readFileSync(0, "utf8"));
      if (Object.keys(packet).length !== names.length || names.some(k => typeof packet[k] !== "string" || !packet[k])) process.exit(1);
      const result = spawnSync(process.execPath, ["packages/cli/src/main.ts","pixel-release","sign","--build","/srv/alpha-release/input.json","--build-sha256",process.argv[4],"--launcher-sha256",process.argv[5],"--commit",process.argv[1],"--run",process.argv[2],"--attempt",process.argv[3],"--json"], {env:{...process.env,...packet}, stdio:["ignore","inherit","inherit"]});
      process.exit(result.status ?? 1);
    ' "$2" "$3" "$4" "$5" "$6"
    ;;
  *) exit 2 ;;
esac
