# OneQA AI direction

OneQA is an intelligent quality engineering platform for 1C. The existing
roadmap leads to a verified Vanessa run with results visible in OneQA. AI
features build on that execution record and its project access controls.

## First assistant workflow

Start with assisted diagnosis of a failed Vanessa scenario. Use the stored
scenario, ordered steps, errors and artifact references as evidence. The first
model-backed version should return a summary, hypotheses with evidence
references, and suggested next checks. If evidence is missing, the output should
say what is missing. A tester can verify a suggestion against the original
result before acting on it.

The scenario details endpoint supplies the same evidence to the run view and
future diagnosis. It is a read-only API and uses the same authorization and
tenant scope as scenario summaries. Artifact references do not include the
file contents.

Evaluate diagnosis on representative failures with known causes. Check that
references resolve to input evidence, distinguish assertion failures from
environment failures where the evidence supports it, and preserve the
original run status. Include examples with incomplete evidence.

## Evolution

- **Assistant.** Add assisted diagnosis, draft test cases traceable to
  requirements, and draft Vanessa scenarios checked against supported steps.
- **Automation.** Build a project-scoped knowledge base for requirements,
  configuration metadata and tests. Use versioned changes to suggest regression
  coverage and updates to affected scenarios.
- **Autonomous workflows.** Build on verified execution and auditability for
  regression selection, test data preparation, defect drafts and release risk
  summaries. Keep execution and changes within the caller's approved scope.

A model gateway can support approved Cloud providers and model endpoints on
the Enterprise network. Enterprise deployments must be able to use the core
platform without external model services. Controlled MCP access, where needed,
builds on existing authorization and audit rules. Start with read-only evidence
and add action capabilities as use cases are verified.

## Diagnosis API

An organization owner or administrator can POST to the scenario details path
with `/diagnosis` appended. Diagnosis requires a failed scenario. OneQA
submits bounded excerpts of the scenario error and failed steps to the model,
without artifact paths, attachments or credentials. Reply hypotheses must cite
evidence IDs from that request. IDs are `scenario` for the scenario error and
`step-{index}` for failed steps. OneQA returns insufficient evidence without
calling the model when no excerpts are available.

To enable model calls, set Spring properties `oneqa.diagnosis.ollama-url` and
`oneqa.diagnosis.model` on the backend. Use a deployment-approved Ollama
instance and locally installed model for offline Enterprise. These settings
apply to the deployment. Error and step excerpts can contain application data,
so configure the endpoint for the data it is authorized to receive. OneQA
returns 503 if model access is unconfigured, 409 for scenarios that did not
fail, and 502 for provider errors or invalid replies. Diagnosis suggestions
are returned to the caller and leave the run and scenario records intact.
