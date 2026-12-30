#!/usr/bin/env bash
# Runs every test and fails if any test was skipped. Database tests skip themselves when Docker is unreachable.
set -euo pipefail
cd "$(dirname "$0")/.."

colima_socket="$HOME/.colima/default/docker.sock"
if [[ -z "${DOCKER_HOST:-}" && ! -S /var/run/docker.sock && -S "$colima_socket" ]]; then
  export DOCKER_HOST="unix://$colima_socket"
fi
if [[ "${DOCKER_HOST:-}" == *"/.colima/"* ]]; then
  # Testcontainers mounts this path inside Colima's VM, where the Mac path does not exist.
  export TESTCONTAINERS_DOCKER_SOCKET_OVERRIDE=/var/run/docker.sock
fi

mvn -B clean verify

python3 - <<'PY'
import glob
import sys
import xml.etree.ElementTree as ET

suites = [ET.parse(path).getroot() for path in glob.glob("*/target/surefire-reports/TEST-*.xml")]
total = sum(int(suite.get("tests")) for suite in suites)
skipped = {suite.get("name"): int(suite.get("skipped")) for suite in suites if int(suite.get("skipped"))}
print(f"Tests: {total}, skipped: {sum(skipped.values())}")
if total == 0 or skipped:
    sys.exit(f"Every test must run. Check that Docker is reachable. Skipped: {sorted(skipped)}")
PY
