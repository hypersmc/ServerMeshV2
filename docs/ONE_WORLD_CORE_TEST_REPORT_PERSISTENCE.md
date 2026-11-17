# One-world core test report persistence

The guided one-world validation suite now writes checkpointed reports to disk instead of dumping the full 23-step result into Minecraft chat.

## Output files

By default the gateway writes to:

```text
test-reports/
```

Each run keeps one timestamped text report and one matching JSON report. The same files are overwritten atomically as the run progresses, so the timestamp identifies the test run rather than every checkpoint.

The gateway also updates:

```text
test-reports/latest.txt
test-reports/latest.json
test-reports/<player>-core-latest.txt
test-reports/<player>-core-latest.json
```

The timestamped report is checkpointed when:

- the test starts;
- a step completes;
- the player disconnects during a running test;
- safe-join hold is observed;
- `/servermesh test report save` is used;
- the test completes or is cancelled;
- the gateway shuts down.

Writes use a temporary file followed by an atomic rename where the filesystem supports it. A normal replacement rename is used as the fallback.

## Commands

```text
/servermesh test report
```

Shows only totals and the text/JSON file paths.

```text
/servermesh test report chat [page]
```

Shows five test entries per page in Minecraft chat.

```text
/servermesh test report save
```

Forces an immediate checkpoint.

```text
/servermesh test reports
```

Lists recent timestamped text reports.

## Configuration

```json
{
  "coreTestReportDirectory": "test-reports",
  "coreTestReportKeepPerPlayer": 20
}
```

`coreTestReportKeepPerPlayer` applies to timestamped report pairs. Set it to `0` to retain all reports.

## JSON content

The JSON report includes:

- player UUID and name;
- suite and schema versions;
- start, update and completion times;
- totals and current step;
- current dimension, authority and position;
- every step's result, note and instructions;
- start/end dimension, shard, position and game mode for observed steps;
- reconnect and safe-join diagnostics when applicable;
- persisted-player-state descriptions captured during the test.
