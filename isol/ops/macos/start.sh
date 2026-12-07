#!/bin/bash
set -euo pipefail

cd "$(dirname "$0")"

if ! docker --context colima-isol info >/dev/null 2>&1; then
    colima start isol --cpu 4 --memory 6 --disk 24 --vm-type vz --mount-type virtiofs
fi

if grep -q '^TUNNEL_TOKEN=[^[:space:]]' .env; then
    docker --context colima-isol compose --profile public up -d
else
    docker --context colima-isol compose up -d
fi
