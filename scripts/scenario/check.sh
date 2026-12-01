#!/usr/bin/env bash
set -euo pipefail
exec java -cp "${SCENARIO_CLASSPATH:?Run through scripts/scenario/run.sh}" Checker
