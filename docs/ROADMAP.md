# OneQA Development Roadmap

Last reconciled on 2026-12-23 against main at `7fbf1e9` (GitHub #22).
Use merged pull requests and CI on main to verify completed work. Planning IDs
and GitHub pull request numbers are independent.

## Product direction

OneQA is a test management and execution platform initially focused on 1C.
The product must support **Cloud (SaaS)** and **Enterprise (on-premises)** from
one shared codebase. Enterprise deployments must ultimately support offline
and air-gapped customer networks, without a mandatory external identity
provider or public-cloud dependency.

## Completed — merged to main

| Delivery | Actual scope | Status |
| --- | --- | --- |
| PR-0001 | Repository bootstrap | Completed earlier |
| PR-0002 | Spring Boot / Modulith bootstrap | Completed earlier |
| PR-0003 | Restore backend CI and local security defaults | Merged |
| PR-0004 | PostgreSQL and Flyway integration | Merged |
| PR-0005 | Organization and workspace tenancy foundation | Merged |
| PR-0006 | Memberships and role-based access policy | Merged |
| PR-0007 | JWT resource server and authorized workspace API | Merged |
| PR-0008 | Cloud/Enterprise Compose, Docker image and startup smoke test | Merged |
| PR-0009 | Local Keycloak overlay and application database recovery | Merged in #7 |
| PR-0010 | Canonical roadmap | Merged in #8 |
| PR-0011 | Identity database recovery and deployment hardening guidance | Merged in #9 |
| PR-0012 | Offline image bundle and no-pull smoke test | Merged in #10 |
| PR-0013 | Tenant-scoped projects API | Merged in #11 |
| PR-0014 | Execution queue, state transitions and history | Merged in #12 |
| PR-0015 | Agent registration, credentials and heartbeat | Merged in #13 |
| PR-0016 | Scenario, step and artifact reference ingestion | Merged in #14 |

The CI runtime updates landed in #15 and #16. GitHub #21 integrated scenario
details, optional assisted diagnosis and the first execution history page.
GitHub #22 connected the worker, dispatch, result replay and run completion.
These integrations include the work from #17–20. Do not apply those branches
again on top of current main.

## Remaining MVP work

| Delivery | Implemented foundation | Outstanding acceptance checks |
| --- | --- | --- |
| PR-0017 | Project-filtered claims, assigned completion and result replay | Abandoned assignments, running cancellation, audit trail and retention |
| PR-0018 | Execution history, queue action and diagnosis | Role-aware project navigation, browser access to evidence and interactive sign-in |
| PR-0019 | Python worker with a local launcher | Run a real 1C scenario on Windows, verify its Allure report, and download the matching screenshot and log |

The [Windows walkthrough](operations/vanessa-first-run.md) covers the demo
launcher and the real environment checklist. Keep the two outcomes separate.
An optional Enterprise Ollama configuration is tracked in #23.

## Cross-cutting quality gates

1. CI must pass on the exact head commit before merge, and on `main` after merge.
2. Cover authentication, authorization and tenant isolation with negative tests.
3. Validate both Cloud and Enterprise configuration paths for relevant changes.
4. Never require public internet connectivity at runtime for Enterprise offline mode.
5. Test backup **and actual restore**, not only successful archive creation.
6. Keep secrets out of Git, Docker images and application logs.
7. Record explicitly what has **not** been tested (for example, full air-gap,
   production HA, real 1C clients, or external identity integration).
8. Do not merge failing or unreviewed changes.

## Deferred / not yet implemented

A complete air-gapped installation with Keycloak login, Jenkins/GitLab
adapters, multi-node HA, SSO federation, production TLS, comprehensive
disaster recovery and observability still need dedicated validation or work.

## Original plan reconciliation

The original README assigned PR-0004 to authentication, PR-0005 to workspace,
PR-0006 to projects, PR-0007 to agent, PR-0008 to executions, PR-0009 to
Vanessa and PR-0010 to an end-to-end run. Those numbers no longer reflect the
actual implementation. This document supersedes that list while retaining the
same long-term product goals.

See [AI direction](architecture/ai-direction.md) for the longer-term assistant
and automation work that builds on the execution roadmap.
