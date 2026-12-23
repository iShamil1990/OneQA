# Vanessa Automation reports

The [worker](../../apps/agent/README.md) accepts OneQA JSON or Allure 2
results and sends each normalized scenario separately.

Agent sends `POST /api/agents/{agentId}/runs/{runId}/vanessa/scenarios` with `X-OneQA-Agent-Token` and JSON:

```json
{
  "externalId": "feature-file:scenario-line",
  "featureName": "Client order",
  "scenarioName": "Create order",
  "status": "PASSED",
  "errorMessage": null,
  "steps": [
    {"index": 0, "text": "Given a client exists", "status": "PASSED", "durationMs": 125, "errorMessage": null}
  ],
  "artifacts": [{"kind": "LOG", "reference": "logs/run-123/scenario.txt"}]
}
```

An active agent must match the running execution and organization. On
assigned runs only the assigned agent may report. Legacy manual starts allow
an active agent from the same organization to submit references. The first
report wins for each `(run_id, external_id)`. Repeating it from the reporting
agent returns the same scenario and artifact IDs. A successful response is
HTTP 201 with an object like this one.

```json
{
  "id": "scenario-uuid",
  "artifacts": [
    {"id": "artifact-uuid", "kind": "LOG", "reference": "logs/run-123/scenario.txt", "sizeBytes": null}
  ]
}
```

Step statuses are PASSED, FAILED and SKIPPED. Artifact kinds are LOG,
SCREENSHOT, ERROR and OTHER. The server stores reference strings as metadata
and never resolves them as file paths or URLs.

## Optional file upload

Send `POST /api/agents/{agentId}/runs/{runId}/vanessa/scenarios/{scenarioId}/artifacts/{artifactId}`
with the same agent header and an `application/octet-stream` body. The agent
must own the active assignment and the scenario. Uploads are available only
for existing LOG (UTF-8) and SCREENSHOT (PNG or JPEG signature) entries.
Empty files return 400, invalid formats 415 and oversized requests 413.
A transaction serializes the 2 MiB file and 16 MiB run limits with other
uploads, agent revocation and run completion. A byte-identical repeat returns
204. Conflicting bytes return 409. Complete the run after delivery.

## Reading reports

A user JWT with organization membership is required. List scenarios at
`GET /api/organizations/{organizationId}/workspaces/{workspaceId}/projects/{projectId}/runs/{runId}/vanessa/scenarios`.
Append `/{scenarioId}` to read ordered steps and attachment metadata.
A null `sizeBytes` indicates a reference without uploaded bytes.

Append `/{scenarioId}/artifacts/{artifactId}` to the list path for a scoped,
non-cacheable download. The server generates an attachment filename and
returns bytes as `application/octet-stream`. Missing content and mismatched
scopes return 404 after membership checks. Diagnosis receives no file bytes.
The initial storage is PostgreSQL. Consider the data in database backups,
capacity planning, retention and deletion policies. Automated expiry and
malware scanning are outside this version.
