const byId = (id) => document.getElementById(id);
const form = byId("project");
const uuid = /^[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}$/i;
let requestController;
let token;
let projectPath;

function element(tag, text) {
  const node = document.createElement(tag);
  node.textContent = text;
  return node;
}

function operation() {
  requestController?.abort();
  requestController = new AbortController();
  byId("notice").textContent = "Loading…";
  return requestController.signal;
}

async function request(path, signal, method = "GET") {
  const response = await fetch(path, {
    method, signal, redirect: "error", cache: "no-store",
    headers: { Authorization: `Bearer ${token}`, Accept: "application/json" },
  });
  if (response.ok) return response.json();
  const messages = {
    401: "The access token is invalid or expired. Load the project with a new token.",
    403: "Your role does not allow this action.",
    404: "The requested result was not found.",
    409: "Only failed scenarios can be analyzed.",
    502: "The diagnosis model did not return a usable response.",
    503: "Diagnosis is unavailable or has not been enabled.",
  };
  throw new Error(messages[response.status] ?? `OneQA request failed (${response.status}).`);
}

async function load(signal, action) {
  try {
    await action();
    if (!signal.aborted) byId("notice").textContent = "";
  } catch (error) {
    if (!signal.aborted) byId("notice").textContent = error.message;
  }
}

function choices(id, items, label, onSelect, empty) {
  const container = byId(id);
  container.replaceChildren();
  if (!items.length) container.append(element("p", empty));
  for (const item of items) {
    const button = element("button", label(item));
    button.type = "button";
    button.setAttribute("aria-pressed", "false");
    button.addEventListener("click", () => {
      for (const other of container.querySelectorAll("button")) other.setAttribute("aria-pressed", "false");
      button.setAttribute("aria-pressed", "true");
      onSelect(item);
    });
    container.append(button);
  }
}

function list(id, items, label, empty) {
  byId(id).replaceChildren(...(items.length ? items.map((item) => element("li", label(item))) : [element("li", empty)]));
}

async function showScenario(path) {
  const signal = operation();
  byId("detail").hidden = true;
  await load(signal, async () => {
    const data = await request(path, signal);
    if (signal.aborted) return;
    byId("scenario-title").textContent = `[${data.scenario.status}] ${data.scenario.scenarioName}`;
    byId("scenario-error").textContent = data.scenario.errorMessage ?? "";
    list("steps", data.steps,
      (step) => `[${step.status}] ${step.text} (step-${step.index})${step.errorMessage ? ` — ${step.errorMessage}` : ""}`,
      "No steps recorded.");
    list("artifacts", data.artifacts, (artifact) => `[${artifact.kind}] ${artifact.reference}`, "No artifact references.");
    byId("diagnosis").replaceChildren();
    const button = byId("diagnose");
    button.disabled = false;
    button.hidden = data.scenario.status !== "FAILED";
    button.onclick = () => analyze(path);
    byId("detail").hidden = false;
  });
}

async function analyze(path) {
  const signal = operation();
  const button = byId("diagnose");
  button.disabled = true;
  byId("diagnosis").replaceChildren();
  await load(signal, async () => {
    const result = await request(`${path}/diagnosis`, signal, "POST");
    if (signal.aborted) return;
    const output = byId("diagnosis");
    output.append(element("h3", "AI diagnosis"), element("p", result.summary));
    for (const hypothesis of result.hypotheses) {
      output.append(element("p", `${hypothesis.explanation} (${hypothesis.evidenceIds.join(", ")})`));
    }
    if (result.nextChecks.length) {
      const checks = element("ul", "");
      checks.append(...result.nextChecks.map((check) => element("li", check)));
      output.append(element("h3", "Suggested checks"), checks);
    }
  });
  if (!signal.aborted) button.disabled = false;
}

async function showRun(run) {
  const signal = operation();
  byId("detail").hidden = true;
  byId("scenarios").replaceChildren();
  const path = `${projectPath}/${run.id}/vanessa/scenarios`;
  await load(signal, async () => {
    const scenarios = await request(path, signal);
    if (!signal.aborted) choices("scenarios", scenarios,
      (scenario) => `[${scenario.status}] ${scenario.scenarioName}`,
      (scenario) => showScenario(`${path}/${scenario.id}`), "No scenarios reported.");
  });
}

form.addEventListener("submit", async (event) => {
  event.preventDefault();
  const signal = operation();
  const data = new FormData(form);
  const [org, workspace, project] = ["organization", "workspace", "project"].map((name) => data.get(name).trim());
  token = data.get("token").trim();
  form.elements.token.value = "";
  byId("results").hidden = true;
  byId("detail").hidden = true;
  byId("scenarios").replaceChildren();
  if (![org, workspace, project].every((id) => uuid.test(id)) || !token) {
    byId("notice").textContent = "Enter three UUIDs and an access token.";
    return;
  }
  projectPath = `/api/organizations/${org}/workspaces/${workspace}/projects/${project}/runs`;
  await load(signal, () => refreshRuns(signal));
});

async function refreshRuns(signal) {
  const runs = await request(projectPath, signal);
  if (signal.aborted) return;
  byId("detail").hidden = true;
  byId("scenarios").replaceChildren();
  choices("runs", runs, (run) => `[${run.status}] ${new Date(run.createdAt).toLocaleString()}`,
    showRun, "No runs recorded.");
  byId("results").hidden = false;
}

byId("refresh").addEventListener("click", () => {
  const signal = operation();
  return load(signal, () => refreshRuns(signal));
});

byId("queue").addEventListener("click", async () => {
  const button = byId("queue");
  button.disabled = true;
  const path = projectPath;
  // Keep a queue request independent of navigation. Aborting it would leave
  // the outcome ambiguous while the server may already have created the run.
  const signal = operation();
  let queued;
  try {
    queued = await request(path, undefined, "POST");
    if (signal.aborted) return;
    await refreshRuns(signal);
    if (!signal.aborted) byId("notice").textContent = `Run queued: ${queued.id}`;
  } catch (error) {
    if (!signal.aborted) {
      byId("notice").textContent = queued
        ? `Run queued: ${queued.id}. Refresh to see it.`
        : error.message;
    }
  } finally {
    button.disabled = false;
  }
});
