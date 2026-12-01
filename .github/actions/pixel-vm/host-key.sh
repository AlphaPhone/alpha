#!/bin/bash
set -euo pipefail
ssh-keygen -A
curl --fail --silent --show-error --retry 5 --noproxy '*' --request PUT \
  --header 'Metadata-Flavor: Google' --data-binary @/etc/ssh/ssh_host_ed25519_key.pub \
  http://metadata.google.internal/computeMetadata/v1/instance/guest-attributes/alpha-release/ed25519
