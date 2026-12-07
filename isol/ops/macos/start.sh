#!/bin/bash
set -euo pipefail

cd "$(dirname "$0")"

if ! docker --context colima-isol info >/dev/null 2>&1; then
    colima start isol --cpu 4 --memory 6 --disk 24 --vm-type vz --mount-type virtiofs
fi

set --
if grep -q '^TUNNEL_TOKEN=[^[:space:]]' .env; then
    set -- "$@" --profile public
fi
if [[ ${ISOL_MISSION_REMOTE_ENABLED:-} == true ]] || {
    [[ -z ${ISOL_MISSION_REMOTE_ENABLED+x} ]] && \
        grep -Eq "^[[:space:]]*(export[[:space:]]+)?ISOL_MISSION_REMOTE_ENABLED[[:space:]]*=[[:space:]]*('true'|\"true\"|true)([[:space:]]*|[[:space:]]+#.*)$" .env
}; then
    set -- "$@" --profile mission
fi
docker --context colima-isol compose "$@" up -d
