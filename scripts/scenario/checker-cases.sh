#!/usr/bin/env bash
# Run inside the scenario image against an isolated ZooKeeper instance.
set -euo pipefail
cd /opt/nis2-legolas
cp="scenario-classes:$(cat scenario-classpath)"
work=$(mktemp -d)
export ZK_CONNECT=127.0.0.1:12181
cat > "$work/zoo.cfg" <<EOF
tickTime=2000
dataDir=$work/data
clientPort=12181
clientPortAddress=127.0.0.1
admin.enableServer=false
EOF
zk=.local/zookeeper/zookeeper-server/target
java -cp "$zk/zookeeper-3.6.2.jar:$zk/lib/*" \
    org.apache.zookeeper.server.quorum.QuorumPeerMain "$work/zoo.cfg" > "$work/server.log" 2>&1 &
server=$!
trap 'kill "$server" 2>/dev/null || true' EXIT
if ! timeout 25 java -cp "$cp" Ready "$ZK_CONNECT" > "$work/ready.log" 2>&1; then
    cat "$work/server.log" "$work/ready.log" >&2
    exit 1
fi

printf 'case\texpected_status\tactual_status\texit_code\tdetail\n'
for test_case in intact missing changed unknown read-error; do
    export TRIAL_DIR="$work/$test_case" ZK_NAMESPACE="/$test_case"
    mkdir "$TRIAL_DIR"
    export CLIENT_JOURNAL="$TRIAL_DIR/client.jsonl"
    java -cp "$cp" Ready "$ZK_CONNECT" "$ZK_NAMESPACE" > "$TRIAL_DIR/setup.log" 2>&1
    case "$test_case" in
        intact)     expected=pass; actual_data=original; acl=world:anyone:cdrwa ;;
        missing)    expected=violation; actual_data= ;;
        changed)    expected=violation; actual_data=changed; acl=world:anyone:cdrwa ;;
        unknown)    expected=inconclusive; actual_data= ;;
        read-error) expected=error; actual_data=original; acl=ip:192.0.2.1:r ;;
    esac
    if [[ -n $actual_data ]]; then
        java -cp "$cp" org.apache.zookeeper.ZooKeeperMain -server "$ZK_CONNECT" \
            create "$ZK_NAMESPACE/record" "$actual_data" "$acl" > "$TRIAL_DIR/create.log" 2>&1
        grep -Fq "Created $ZK_NAMESPACE/record" "$TRIAL_DIR/create.log"
    fi
    printf '{"event":"request","id":0,"time":"2026-01-01T00:00:00Z","path":"%s/record","data_base64":"b3JpZ2luYWw="}\n' \
        "$ZK_NAMESPACE" > "$CLIENT_JOURNAL"
    if [[ $test_case != unknown ]]; then
        printf '%s\n' '{"event":"response","id":0,"time":"2026-01-01T00:00:01Z","code":"OK"}' >> "$CLIENT_JOURNAL"
    fi
    status=0
    timeout 25 java -cp "$cp" Checker > "$TRIAL_DIR/check.log" 2>&1 || status=$?
    python3 - "$test_case" "$expected" "$status" <<'PY'
import json
import os
import sys
from pathlib import Path

case, expected, code = sys.argv[1:]
verdict = json.loads((Path(os.environ["TRIAL_DIR"]) / "verdict.json").read_text())
assert verdict["status"] == expected, verdict
assert int(code) == (1 if case == "read-error" else 0), code
assert verdict["confirmed"] == (0 if case == "unknown" else 1), verdict
assert verdict["unknown"] == (1 if case == "unknown" else 0), verdict
findings = [finding["type"] for finding in verdict["findings"]]
assert findings == {"missing": ["missing"], "changed": ["data_mismatch"]}.get(case, []), verdict
detail = ", ".join(findings) or f'confirmed={verdict["confirmed"]}, unknown={verdict["unknown"]}'
if case == "read-error":
    detail = verdict["error"]
    assert "NoAuth" in detail, verdict
print(case, expected, verdict["status"], code, detail, sep="\t")
PY
done
