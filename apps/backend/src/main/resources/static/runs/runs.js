const byId = (id) => document.getElementById(id);
const uuid = /^[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}$/i;
let controller;
let token;
let keycloak;
const redirectUri = new URL("/runs/index.html", location.origin).href;
let projects = [];
let projectPath;
let canManage = false;
let selectedRun;
let selectedScenario;

function element(tag, text, className) {
  const node = document.createElement(tag);
  node.textContent = text;
  if (className) node.className = className;
  return node;
}

function badge(status, count) {
  const label = status[0] + status.slice(1).toLowerCase();
  const node = element("span", count == null ? label : count + " " + label.toLowerCase(), "badge");
  node.dataset.status = status;
  return node;
}

function duration(ms) {
  if (ms < 1000) return ms + " ms";
  if (ms < 60000) return (ms / 1000).toFixed(1) + " s";
  return Math.floor(ms / 60000) + " min " + Math.floor(ms % 60000 / 1000) + " s";
}

function notice(message = "", error = false) {
  byId("notice").textContent = message;
  byId("notice").dataset.error = String(error);
}

// Only the most recent navigation may replace the visible project or evidence.
async function navigate(action) {
  controller?.abort();
  controller = new AbortController();
  const { signal } = controller;
  notice("Loading…");
  try {
    await action(signal);
    if (!signal.aborted) notice();
  } catch (error) {
    if (!signal.aborted) notice(error.message, true);
  }
}

async function request(path, signal, method = "GET", download = false) {
  const client = keycloak;
  if (client) {
    try {
      await client.updateToken(30);
    } catch {
      if (client === keycloak) endSession();
      throw new Error("Your session expired. Sign in again.");
    }
  }
  const accessToken = client ? client.token : token;
  if (!accessToken || client !== keycloak || signal?.aborted) throw new Error("Sign in again.");
  const response = await fetch(path, {
    method, signal, redirect: "error", cache: "no-store",
    headers: { Authorization: "Bearer " + accessToken, Accept: download ? "application/octet-stream" : "application/json" },
  });
  if (response.status === 401 && client && client === keycloak) {
    endSession("OneQA rejected the session. Check the API audience or sign in again.");
  }
  if (response.ok) return download ? response : response.json();
  const messages = {
    401: "Your access token is invalid or expired. Connect again with a new token.",
    403: "Your role does not allow this action.",
    404: "The requested result was not found.",
    409: "Only failed scenarios can be analyzed.",
    502: "The diagnosis model did not return a usable response.",
    503: "Diagnosis is unavailable or has not been enabled.",
  };
  throw new Error(messages[response.status] || "OneQA request failed (" + response.status + ").");
}

function choices(id, items, selected, render, onSelect, empty) {
  const container = byId(id);
  container.replaceChildren();
  if (!items.length) container.append(element("p", empty, "muted"));
  for (const item of items) {
    const button = element("button", "");
    button.type = "button";
    button.setAttribute("aria-pressed", String(item.id === selected));
    render(button, item);
    button.addEventListener("click", () => {
      container.querySelector('[aria-pressed="true"]')?.setAttribute("aria-pressed", "false");
      button.setAttribute("aria-pressed", "true");
      navigate((signal) => onSelect(item, signal));
    });
    container.append(button);
  }
  const current = container.querySelector('[aria-pressed="true"]');
  if (current) container.scrollTop = current.offsetTop - container.offsetTop;
}

function renderRun(button, run) {
  const meta = element("span", "", "meta");
  meta.append(badge(run.status), element("small", "#" + run.id.slice(0, 8)));
  button.append(meta, element("span", new Date(run.createdAt).toLocaleString()));
  button.title = run.id;
  if (run.startedAt && run.finishedAt) {
    button.append(element("small", duration(Date.parse(run.finishedAt) - Date.parse(run.startedAt))));
  }
}

async function refreshRuns(signal, preferred = selectedRun) {
  const runs = await request(projectPath, signal);
  if (signal.aborted) return;
  const active = runs.find((run) => run.id === preferred) || runs[0];
  byId("run-count").textContent = runs.length;
  byId("results").hidden = false;
  byId("scenario-panel").hidden = true;
  byId("detail").hidden = true;
  choices("runs", runs, active?.id, renderRun, showRun, "No runs recorded for this project.");
  if (active) await showRun(active, signal);
}

async function showRun(run, signal) {
  if (selectedRun !== run.id) selectedScenario = undefined;
  selectedRun = run.id;
  byId("detail").hidden = true;
  byId("scenario-panel").hidden = true;
  const path = projectPath + "/" + run.id + "/vanessa/scenarios";
  const scenarios = await request(path, signal);
  if (signal.aborted) return;
  const active = scenarios.find((item) => item.id === selectedScenario)
    || scenarios.find((item) => item.status === "FAILED") || scenarios[0];
  byId("case-count").textContent = scenarios.length;
  const breakdown = byId("breakdown");
  breakdown.replaceChildren();
  for (const status of ["FAILED", "PASSED", "SKIPPED"]) {
    const count = scenarios.filter((item) => item.status === status).length;
    if (count) breakdown.append(badge(status, count));
  }
  const empty = {
    QUEUED: "Waiting for a Vanessa agent. Refresh to check the queue.",
    RUNNING: "Waiting for the first scenario report.",
    FAILED: "No results received. Check launcher.log and the report directory on the agent.",
  };
  byId("scenario-panel").hidden = false;
  const select = (scenario, nextSignal) => showScenario(path, scenario, nextSignal);
  choices("scenarios", scenarios, active?.id, (button, item) => {
    button.append(badge(item.status), element("span", item.scenarioName), element("small", item.featureName));
  }, select, empty[run.status] || "No scenarios reported.");
  if (active) await select(active, signal);
}

async function showScenario(base, scenario, signal) {
  selectedScenario = scenario.id;
  byId("detail").hidden = true;
  const path = base + "/" + scenario.id;
  const data = await request(path, signal);
  if (signal.aborted) return;
  byId("scenario-status").replaceChildren(badge(data.scenario.status));
  byId("feature").textContent = data.scenario.featureName;
  byId("scenario-title").textContent = data.scenario.scenarioName;
  byId("scenario-error").textContent = data.scenario.errorMessage || "";
  const steps = byId("steps");
  steps.replaceChildren();
  if (!data.steps.length) steps.append(element("li", "No steps recorded.", "muted"));
  for (const step of data.steps) {
    const item = element("li", "");
    const meta = element("div", "", "meta");
    meta.append(badge(step.status), "step-" + step.index);
    if (step.durationMs != null) meta.append(element("small", duration(step.durationMs)));
    item.append(meta, element("p", step.text, "step-text"));
    if (step.errorMessage) item.append(element("p", step.errorMessage, "error"));
    steps.append(item);
  }
  renderArtifacts(data.artifacts, path, signal);
  byId("diagnosis").replaceChildren();
  const button = byId("diagnose");
  button.disabled = false;
  button.hidden = !canManage || data.scenario.status !== "FAILED";
  button.onclick = () => analyze(path, signal);
  byId("detail").hidden = false;
}

function renderArtifacts(artifacts, path, signal) {
  const list = byId("artifacts");
  list.replaceChildren();
  if (!artifacts.length) list.append(element("li", "No artifacts recorded.", "muted"));
  for (const artifact of artifacts) {
    const item = element("li", "");
    const row = element("div", "", "download");
    const kind = artifact.kind[0] + artifact.kind.slice(1).toLowerCase();
    if (artifact.sizeBytes > 0 && uuid.test(artifact.id)) {
      const button = element("button", "Download", "secondary");
      button.type = "button";
      button.setAttribute("aria-label", "Download " + kind.toLowerCase() + " " + artifact.reference);
      button.onclick = () => downloadFile(path + "/artifacts/" + artifact.id, button, signal);
      const size = artifact.sizeBytes < 1024 ? artifact.sizeBytes + " B" : Math.ceil(artifact.sizeBytes / 1024) + " KiB";
      row.append(element("strong", kind + " · " + size), button);
    } else {
      row.append(element("strong", kind + " · Reference only"));
    }
    item.append(row, element("small", artifact.reference));
    list.append(item);
  }
}

async function downloadFile(path, button, signal) {
  button.disabled = true;
  try {
    const response = await request(path, signal, "GET", true);
    const file = await response.blob();
    if (signal.aborted) return;
    const disposition = response.headers.get("Content-Disposition") || "";
    const name = disposition.match(/filename="(oneqa-[0-9a-f-]+\.(?:png|jpg|txt))"/i);
    const link = document.createElement("a");
    link.download = name?.[1] || "oneqa-artifact.bin";
    link.href = URL.createObjectURL(file);
    link.click();
    setTimeout(() => URL.revokeObjectURL(link.href), 30000);
    notice();
  } catch (error) {
    if (!signal.aborted) notice(error.message, true);
  } finally {
    button.disabled = false;
  }
}

async function analyze(path, signal) {
  const button = byId("diagnose");
  button.disabled = true;
  const output = byId("diagnosis");
  output.replaceChildren(element("p", "Analyzing failure…"));
  try {
    const result = await request(path + "/diagnosis", signal, "POST");
    if (signal.aborted) return;
    output.replaceChildren(element("h3", "AI diagnosis"), element("p", result.summary));
    for (const hypothesis of result.hypotheses) {
      output.append(element("p", hypothesis.explanation + " (" + hypothesis.evidenceIds.join(", ") + ")"));
    }
    if (result.nextChecks.length) {
      const checks = element("ul", "");
      checks.append(...result.nextChecks.map((check) => element("li", check)));
      output.append(element("h3", "Suggested checks"), checks);
    }
  } catch (error) {
    if (!signal.aborted) output.replaceChildren(element("p", error.message, "error"));
  } finally {
    if (!signal.aborted) button.disabled = false;
  }
}

function openProject(signal) {
  const item = projects[byId("project").selectedIndex];
  selectedRun = selectedScenario = undefined;
  byId("results").hidden = true;
  projectPath = "/api/organizations/" + item.organizationId + "/workspaces/" + item.workspaceId
    + "/projects/" + item.id + "/runs";
  canManage = ["OWNER", "ADMIN"].includes(item.role);
  byId("queue").hidden = !canManage;
  byId("role").textContent = item.role;
  return refreshRuns(signal);
}

async function loadProjects() {
  byId("load").disabled = true;
  await navigate(async (signal) => {
    const items = await request("/api/me/projects", signal);
    if (signal.aborted) return;
    if (!items.length) throw new Error("No accessible projects. Ask an administrator to check your membership.");
    projects = items;
    byId("project").replaceChildren(...projects.map((item) =>
      new Option([item.organization, item.workspace, item.name].join(" / "), item.id)));
    byId("connect").hidden = true;
    byId("toolbar").hidden = false;
    byId("disconnect").hidden = false;
    await openProject(signal);
  });
  if (!byId("connect").hidden) token = undefined;
  byId("load").disabled = false;
}

byId("manual").addEventListener("submit", (event) => {
  event.preventDefault();
  if (byId("manual").hidden) return;
  const accessToken = byId("token").value.trim();
  byId("token").value = "";
  if (!accessToken) return notice("Enter your OneQA access token.", true);
  token = accessToken;
  loadProjects();
});

function clearView() {
  controller?.abort();
  token = projectPath = selectedRun = selectedScenario = undefined;
  projects = [];
  canManage = false;
  byId("connect").hidden = false;
  for (const id of ["disconnect", "toolbar", "results", "scenario-panel", "detail"]) byId(id).hidden = true;
  for (const id of ["project", "role", "runs", "scenarios", "feature", "scenario-title", "scenario-error",
                    "steps", "artifacts", "diagnosis", "breakdown", "scenario-status", "case-count", "run-count"]) {
    byId(id).replaceChildren();
  }
  byId("diagnose").onclick = null;
  notice();
}

function endSession(message = "Your session expired. Sign in again.") {
  clearView();
  keycloak?.clearToken();
  keycloak = undefined;
  byId("sso").hidden = false;
  byId("sign-in").disabled = false;
  notice(message, true);
}

byId("disconnect").addEventListener("click", async () => {
  const client = keycloak;
  clearView();
  if (!client) return byId("token").focus();
  keycloak = undefined;
  byId("sign-in").disabled = true;
  try {
    await client.logout({ redirectUri, logoutMethod: "POST" });
  } catch {
    notice("Disconnected locally. Sign out of Keycloak separately.", true);
  } finally {
    client.clearToken();
    byId("sign-in").disabled = false;
  }
});

async function initializeLogin() {
  const response = await fetch("/api/system/browser-login", { cache: "no-store", redirect: "error" });
  if (!response.ok) throw new Error();
  const settings = await response.json();
  if (settings.enabled === false) {
    byId("manual").hidden = false;
    return;
  }
  if (!settings.enabled || !window.isSecureContext) throw new Error();
  const { default: Keycloak } = await import("./vendor/keycloak/keycloak.js");
  const client = new Keycloak({ url: settings.url, realm: settings.realm, clientId: settings.clientId });
  const signedIn = await client.init({
    flow: "standard", pkceMethod: "S256", useNonce: true, responseMode: "fragment",
    checkLoginIframe: false, redirectUri, logoutMethod: "POST",
  });
  const login = byId("sign-in");
  login.onclick = async () => {
    login.disabled = true;
    try {
      await client.login({ redirectUri });
    } catch {
      login.disabled = false;
      notice("Unable to start sign-in. Please try again.", true);
    }
  };
  byId("sso").hidden = false;
  if (signedIn) {
    keycloak = client;
    byId("disconnect").textContent = "Sign out";
    byId("disconnect").hidden = false;
    login.disabled = true;
    await loadProjects();
  }
}

byId("retry").onclick = () => location.replace(redirectUri);
window.addEventListener("pageshow", (event) => {
  if (event.persisted) location.replace(redirectUri);
});

byId("project").addEventListener("change", () => navigate(openProject));
byId("refresh").addEventListener("click", () => navigate(refreshRuns));
byId("queue").addEventListener("click", async () => {
  const button = byId("queue");
  button.disabled = true;
  const { signal } = controller;
  // Do not cancel a write on navigation. It may already have reached the server.
  try {
    const queued = await request(projectPath, undefined, "POST");
    if (!signal.aborted) {
      await navigate(async (next) => {
        try {
          await refreshRuns(next, queued.id);
        } catch {
          throw new Error("Run queued (" + queued.id + "). Refresh to see its status.");
        }
      });
    }
  } catch (error) {
    if (!signal.aborted) notice(error.message, true);
  } finally {
    button.disabled = false;
  }
});

initializeLogin().catch(() => {
  history.replaceState(null, "", redirectUri);
  byId("retry").hidden = false;
  notice("Sign-in could not be initialized. Check the connection and use HTTPS or localhost.", true);
});
