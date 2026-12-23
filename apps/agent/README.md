# OneQA Vanessa worker

The worker needs Python 3.10+ and a locally configured Vanessa launcher. Register
an agent with the `vanessa` capability and supply its token through the
`ONEQA_AGENT_TOKEN` environment variable. Use a dedicated agent identity and a
persistent, private state directory for each worker.

```text
python apps/agent/worker.py --url https://oneqa.example --agent-id AGENT_UUID --project-id PROJECT_UUID --state-dir DIRECTORY -- LAUNCHER ARG1 ARG2
```

The launcher command is configured on the worker host. In the default mode
it must run the configured Vanessa suite and write a UTF-8 JSON array of
[OneQA scenario objects](../../docs/architecture/vanessa-results.md) to
`ONEQA_REPORT_PATH`. Its output is captured in `launcher.log` in the run
directory. A nonzero exit code or failed scenario sets the run to `FAILED`.
Artifact references may be included in the report.

Run the command periodically with a scheduler that prevents overlapping
invocations. Each invocation claims at most one run. If a delivery fails after
the report is saved, the next invocation retries sending it. The backend retains
the first report for each external scenario ID. If the worker is interrupted
before saving the report, it leaves the assignment for operator recovery and
will avoid silently rerunning the same suite.

Run the worker test with `python -m unittest discover -s apps/agent`. It covers
claim, a local launcher, interrupted delivery, and final status against a test
HTTP endpoint. The actual 1C launcher configuration is environment-specific.

## Vanessa Automation and Allure 2

See the [Windows walkthrough](../../docs/operations/vanessa-first-run.md) for a
disposable project, a demo run and a 1C launch example. The worker can now
collect [Allure result files](https://allurereport.org/docs/how-it-works-test-result-file/)
directly. The default `--report-format oneqa` retains the JSON launcher contract.

```text
python apps/agent/worker.py --url https://oneqa.example --agent-id AGENT_UUID --project-id PROJECT_UUID --state-dir DIRECTORY --report-format allure -- LAUNCHER ARG1 ARG2
```

Each claim creates a new private `allure-results` folder below the run directory.
The launcher receives `ONEQA_ALLURE_DIR`, `VANESSA_allurepath` and
`VANESSA_allurecreatereport=true`. Leave the VA base export directory empty.
Only this directory's direct `*-result.json` and `*-container.json` files are
read. The worker accepts UTF-8 with or without a BOM. Containers supply setup
and teardown steps by result UUID. Nested steps are stored in pre-order.
Attempts with distinct UUIDs are retained. The final scenario status takes
precedence over individual step statuses, including handled exceptions.
Failed, broken, unknown and pending outcomes map to FAILED. An all-skipped
Allure run, an empty or malformed report, duplicate UUIDs, a nonzero exit
or a timeout cannot produce a passing run. The report limit is 64 MiB total,
1,000 steps per scenario and 50 distinct artifact references per scenario.
Error text and names are shortened to the API field limits.

Add `--upload-attachments` before `--` only for approved data. This requires
Allure mode. The agent sends eligible regular files named
`<uuid>-attachment.{png,jpg,jpeg,txt,log}` from the run directory. Missing,
oversized or changed files remain references. Upload rejections 413 and 415
leave a reference and a warning. A network failure interrupts delivery.
Replay verifies the original
file digest and skips previously stored bytes. Keep the same flags on retry.
The worker never forwards the agent credential to the launcher. Screenshots,
names, steps, errors and logs may contain customer data. Restrict access to
the state directory, mask sensitive values before export and plan retention
on both the agent and the backend.
