# Agent registration protocol (PR-0015)

An agent is registered to one organization. Use a dedicated identity for each worker.

## Management (user JWT)

- `POST /api/organizations/{organizationId}/agents` (OWNER/ADMIN): JSON `{"name":"win-01","capabilities":["vanessa","windows"]}`. Returns `201` with `{"id":"UUID","token":"secret"}`. The token is returned **only once**.
- `GET /api/organizations/{organizationId}/agents` (any organization member): lists agents, capabilities, timestamps and revocation state; **never** returns tokens.
- `DELETE /api/organizations/{organizationId}/agents/{agentId}` (OWNER/ADMIN): revokes credentials. Returns `204` or `404`.

## Agent heartbeat (agent credential)

- `POST /api/agents/{agentId}/heartbeat` with `X-OneQA-Agent-Token: <registration token>`.
- Returns `204` and updates `last_seen_at` if credentials are valid and not revoked; otherwise `401`.
- The endpoint is exempt from user-JWT authentication **only** to allow its own per-agent credential check.
- Use HTTPS; do not log the registration token or include it in URLs. Store it securely on the agent host.
- Only SHA-256 hashes of 256-bit random agent tokens are stored in the database. This is appropriate for high-entropy random secrets, not user passwords.
- For offline Enterprise deployments, credentials and heartbeats remain local to the OneQA instance.

## Vanessa run dispatch

Register the agent with the `vanessa` capability. Send the agent token in
`X-OneQA-Agent-Token` for each request.

1. POST `/api/agents/{agentId}/runs/claim?projectId={projectId}`. The worker
   always requests its configured project. Without the filter the organization
   queue is used. A `200` response contains
   `runId` and `projectId`. The oldest available queued run in the agent's
   organization matching the filter becomes running. A repeat claim returns the current assignment.
   A `204` response means there is no available run.
2. Submit scenario outcomes through the
   [Vanessa results API](vanessa-results.md) and upload approved files before completion.
3. POST `/api/agents/{agentId}/runs/{runId}/finish` with
   `{"status":"PASSED"}` or `{"status":"FAILED"}`. The assigned agent can
   retry the same completion request and receive `204`. A conflicting result
   or assignment returns `409`.

This protocol covers dispatch and completion. A runner must map the project ID
to its configured test suite. Expiration and recovery of abandoned assignments
require a follow-up delivery.
