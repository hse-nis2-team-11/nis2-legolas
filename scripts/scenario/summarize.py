"""Summarize the preserved inputs for the checkpoint-2 demonstration."""

import csv
from datetime import datetime
import gzip
import json
from pathlib import Path
import sys


def main(directory):
    phases = {}
    with (directory / "phases.tsv").open() as source:
        for timestamp, event in csv.reader(source, delimiter="\t"):
            phases[event] = datetime.fromisoformat(timestamp.replace("Z", "+00:00"))

    def seconds(start, end):
        return f"{(phases[end] - phases[start]).total_seconds():.3f}"

    scenario = json.loads((directory / "scenario.json").read_text())
    trial_id = json.loads((directory / "orch.json").read_text())["trial_id"]
    verdict = json.loads((directory / "verdict.json").read_text())
    with gzip.open(directory / "orch.csv.gz", "rt") as source:
        events = csv.reader(source)
        next(events)
        # This Legolas revision writes time then type, despite the header.
        grants = sum(row[1] == "5" for row in events)
    with (directory / "injection-server.log").open() as source:
        executed = sum("LegolasAgent injecting exception " in line for line in source)

    writer = csv.writer(sys.stdout, delimiter="\t", lineterminator="\n")
    writer.writerow(
        [
            "policy", "trial_id", "clients", "granted_injections", "executed_injections",
            "requests", "confirmed", "unknown", "verdict",
            "write_seconds", "recovery_seconds", "check_seconds", "total_seconds",
        ]
    )
    writer.writerow(
        [
            scenario["policy"], trial_id, scenario["client_count"], grants, executed,
            verdict["requests"], verdict["confirmed"], verdict["unknown"], verdict["status"],
            seconds("write_start", "write_exit_0"),
            seconds("restart_start", "recovery_exit_0"),
            seconds("check_start", "check_exit_0"),
            seconds("prepare_start", "completed"),
        ]
    )


if __name__ == "__main__":
    main(Path(sys.argv[1]))
