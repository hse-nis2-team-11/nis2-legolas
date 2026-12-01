#!/usr/bin/env bash
# Run inside a fresh checkpoint image with a mounted /results directory.
set -euo pipefail
scenario_dir=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)
if [[ $# == 2 && $1 == --config ]]; then
    exec python3 "$scenario_dir/config.py" "$2"
fi

cd "$scenario_dir/../.."
if [[ $# != 5 ]]; then
    echo 'Usage: run.sh --config SCENARIO.json' >&2
    echo '   or: run.sh /results/NEW_DIR WRITER CHECKER None|Random|RoundRobinStateOp PHASE_TIMEOUT_SECONDS' >&2
    exit 2
fi
case "$4" in None|Random|RoundRobinStateOp) ;; *) exit 2 ;; esac
legolas=$PWD/.local/legolas
workspace=$legolas/workspace/legolas-zk
[[ ! -e "$workspace" ]] || { echo 'Use a fresh container' >&2; exit 1; }
if [[ -z ${SCENARIO_CONFIG_JSON:-} && -e "$1" ]]; then
    echo 'Use a new result directory' >&2
    exit 1
fi
export JAVA_TOOL_OPTIONS='-Xmx512m -XX:ActiveProcessorCount=2 -Djava.rmi.server.hostname=127.0.0.1 -Djava.net.preferIPv4Stack=true -Duser.name=legolas'
export ZK_SERVER_HEAP=512
(cd "$legolas" && bash scripts/experiment/setup-legolas-zookeeper.sh ../zookeeper 3.6.2)
for cfg in "$workspace"/conf-*/zoo.cfg; do
    printf '\nclientPortAddress=127.0.0.1\nadmin.enableServer=false\n' >> "$cfg"
done
export SCENARIO_CLASSPATH="scenario-classes:$(cat scenario-classpath)"
exec java -cp "$SCENARIO_CLASSPATH" Trial "$workspace/legolas-zk.properties" "$@"
