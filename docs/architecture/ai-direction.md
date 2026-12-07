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
