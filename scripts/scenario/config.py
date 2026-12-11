"""Load a JSON scenario and start the configured attempts with the built-in hooks."""

import json
import os
from pathlib import Path
import sys


DEFAULTS = {
    "policy": "None",
    "trial_count": 1,
    "phase_timeout_seconds": 30,
    "server_count": 3,
    "client_count": 3,
    "record_count": 90,
    "seed": 0,
}


def unique_fields(pairs):
    fields = {}
    for key, value in pairs:
        if key in fields:
            raise ValueError(f"duplicate field {key!r}")
        fields[key] = value
    return fields


def read_config(path):
    with path.open(encoding="utf-8") as file:
        config = json.load(file, object_pairs_hook=unique_fields)
    if not isinstance(config, dict):
        raise ValueError("expected a JSON object")
    unknown = config.keys() - DEFAULTS.keys() - {"results_dir"}
    if unknown:
        raise ValueError(f"unknown fields: {', '.join(sorted(unknown))}")

    config = DEFAULTS | config
    results = config.get("results_dir")
    if not isinstance(results, str) or not results.startswith("/") or "\0" in results:
        raise ValueError("results_dir must be an absolute path prefix inside the container")
    if not Path(os.path.normpath(results)).name:
        raise ValueError("results_dir must include a directory name")
    if config["policy"] not in ("None", "Random", "RoundRobinStateOp"):
        raise ValueError("policy must be None, Random or RoundRobinStateOp")

    for key, minimum, maximum in (
        ("trial_count", 1, 2**31 - 1),
        ("phase_timeout_seconds", 1, 2**31 - 1),
        ("server_count", 1, 102),
        ("client_count", 1, 2**31 - 1),
        ("record_count", 1, 2**31 - 1),
        ("seed", -(2**63), 2**63 - 1),
    ):
        value = config[key]
        if type(value) is not int or not minimum <= value <= maximum:
            raise ValueError(f"{key} must be an integer between {minimum} and {maximum}")
    if config["record_count"] < config["client_count"]:
        raise ValueError("record_count must be at least client_count")
    return config


def main(path):
    try:
        config = read_config(path)
    except (OSError, ValueError) as error:
        print(f"{path}: {error}", file=sys.stderr)
        return 2

    env = os.environ.copy()
    env.update(
        SCENARIO_TRIAL_COUNT=str(config["trial_count"]),
        ZK_SERVER_COUNT=str(config["server_count"]),
        ZK_CLIENT_COUNT=str(config["client_count"]),
        ZK_RECORD_COUNT=str(config["record_count"]),
        ZK_SEED=str(config["seed"]),
        SCENARIO_CONFIG_JSON=json.dumps(config, indent=2),
    )
    args = [
        "bash",
        str(Path(__file__).with_name("run.sh")),
        config["results_dir"],
        "scripts/scenario/write.sh",
        "scripts/scenario/check.sh",
        config["policy"],
        str(config["phase_timeout_seconds"]),
    ]
    os.execve("/bin/bash", args, env)


if __name__ == "__main__":
    sys.exit(main(Path(sys.argv[1])))
