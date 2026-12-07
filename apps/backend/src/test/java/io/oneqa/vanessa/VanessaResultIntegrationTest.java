package io.oneqa.vanessa;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import io.oneqa.agent.AgentService;
import io.oneqa.bootstrap.OneQaApplication;
import io.oneqa.execution.ExecutionService;
import io.oneqa.project.ProjectService;
import io.oneqa.workspace.OrganizationAccessService;
import io.oneqa.workspace.OrganizationAccessService.Role;
import io.oneqa.workspace.WorkspaceService;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest(classes = OneQaApplication.class)
@AutoConfigureMockMvc
class VanessaResultIntegrationTest {
    @Autowired AgentService agents;
    @Autowired ExecutionService runs;
    @Autowired VanessaResultService results;
    @Autowired WorkspaceService workspaces;
    @Autowired ProjectService projects;
    @Autowired OrganizationAccessService access;
    @Autowired MockMvc mvc;
    @Autowired com.fasterxml.jackson.databind.ObjectMapper json;

    @Test
    void servesRunViewWithoutMakingResultsPublic() throws Exception {
        mvc.perform(get("/runs/index.html")).andExpect(status().isOk());
        mvc.perform(get("/runs/runs.js")).andExpect(status().isOk());
        mvc.perform(get("/runs/runs.css")).andExpect(status().isOk());
        mvc.perform(get("/api/organizations/{org}/workspaces/{workspace}/projects/{project}/runs",
            UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID()))
            .andExpect(status().isUnauthorized());
    }

    @Test
    void ingestRequiresAgentTokenMatchingTenantAndRunningRun() throws Exception {
        UUID orgId = workspaces.createOrganization("VA " + UUID.randomUUID());
        UUID other = workspaces.createOrganization("Other VA " + UUID.randomUUID());
        UUID workspace = workspaces.createWorkspace(orgId, "Main");
        UUID project = projects.create(orgId, workspace, "Tests", null);
        UUID run = runs.queue(orgId, workspace, project);
        AgentService.Registration agent = agents.register(orgId, "runner-" + UUID.randomUUID(), List.of("vanessa"));
        AgentService.Registration outsider = agents.register(other, "outsider-" + UUID.randomUUID(), List.of("vanessa"));
        String url = "/api/agents/{agentId}/runs/{runId}/vanessa/scenarios";
        String body = """
            {"externalId":"scenario-1","featureName":"Feature","scenarioName":"Test",
             "status":"PASSED","steps":[{"index":0,"text":"Given something","status":"PASSED","durationMs":100}],
             "artifacts":[{"kind":"LOG","reference":"logs/run-1.txt"}]}
            """;
        mvc.perform(post(url, agent.id(), run).header("X-OneQA-Agent-Token", agent.token())
            .contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isForbidden());
        assertTrue(runs.transition(orgId, workspace, project, run, ExecutionService.Status.RUNNING));
        mvc.perform(post(url, agent.id(), run).contentType(MediaType.APPLICATION_JSON).content(body))
            .andExpect(status().isForbidden());
        mvc.perform(post(url, outsider.id(), run).header("X-OneQA-Agent-Token", outsider.token())
            .contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isForbidden());
        mvc.perform(post(url, agent.id(), run).header("X-OneQA-Agent-Token", agent.token())
            .contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isCreated());
        var scenarios = results.list(orgId, workspace, project, run);
        assertEquals(1, scenarios.size());
        assertTrue(results.list(other, workspace, project, run).isEmpty());
        UUID scenarioId = scenarios.getFirst().id();
        UUID member = access.createUser(UUID.randomUUID() + "@example.test");
        access.addMember(orgId, member, Role.MEMBER);
        access.addMember(other, member, Role.MEMBER);
        String details = "/api/organizations/{org}/workspaces/{ws}/projects/{project}"
            + "/runs/{run}/vanessa/scenarios/{scenario}";
        mvc.perform(get(details, orgId, workspace, project, run, scenarioId))
            .andExpect(status().isUnauthorized());
        mvc.perform(get(details, other, workspace, project, run, scenarioId)
            .with(jwt().jwt(t -> t.subject(member.toString())))).andExpect(status().isNotFound());
        mvc.perform(get(details, orgId, workspace, project, UUID.randomUUID(), scenarioId)
            .with(jwt().jwt(t -> t.subject(member.toString())))).andExpect(status().isNotFound());
        mvc.perform(get(details, orgId, workspace, project, run, scenarioId)
            .with(jwt().jwt(t -> t.subject(member.toString()))))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.scenario.externalId").value("scenario-1"))
            .andExpect(jsonPath("$.steps[0].text").value("Given something"))
            .andExpect(jsonPath("$.steps[0].durationMs").value(100))
            .andExpect(jsonPath("$.artifacts[0].reference").value("logs/run-1.txt"));
        UUID owner = access.createUser(UUID.randomUUID() + "@example.test");
        access.addMember(orgId, owner, Role.OWNER);
        String diagnosis = details + "/diagnosis";
        mvc.perform(post(diagnosis, orgId, workspace, project, run, scenarioId)
            .with(jwt().jwt(t -> t.subject(member.toString())))).andExpect(status().isForbidden());
        mvc.perform(post(diagnosis, orgId, workspace, project, UUID.randomUUID(), scenarioId)
            .with(jwt().jwt(t -> t.subject(owner.toString())))).andExpect(status().isNotFound());
        mvc.perform(post(diagnosis, orgId, workspace, project, run, scenarioId)
            .with(jwt().jwt(t -> t.subject(owner.toString())))).andExpect(status().isConflict());
        assertTrue(runs.transition(orgId, workspace, project, run, ExecutionService.Status.PASSED));
        mvc.perform(post(url, agent.id(), run).header("X-OneQA-Agent-Token", agent.token())
            .contentType(MediaType.APPLICATION_JSON).content(body.replace("scenario-1","scenario-2")))
            .andExpect(status().isForbidden());
    }

    @Test
    void assignedAgentCanReportAndFinishItsRun() throws Exception {
        UUID org = workspaces.createOrganization("Dispatch " + UUID.randomUUID());
        UUID other = workspaces.createOrganization("Other dispatch " + UUID.randomUUID());
        UUID workspace = workspaces.createWorkspace(org, "Main");
        UUID project = projects.create(org, workspace, "Tests", null);
        UUID owner = access.createUser(UUID.randomUUID() + "@example.test");
        access.addMember(org, owner, Role.OWNER);
        var operator = jwt().jwt(t -> t.subject(owner.toString()));
        String history = "/api/organizations/{org}/workspaces/{ws}/projects/{project}/runs";
        var created = mvc.perform(post(history, org, workspace, project).with(operator))
            .andExpect(status().isCreated()).andReturn();
        UUID run = UUID.fromString(json.readTree(created.getResponse().getContentAsByteArray()).get("id").asText());
        var agent = agents.register(org, "first", List.of("vanessa"));
        var peer = agents.register(org, "second", List.of("vanessa"));
        var outsider = agents.register(other, "outsider", List.of("vanessa"));
        String claim = "/api/agents/{agentId}/runs/claim";
        String finish = "/api/agents/{agentId}/runs/{runId}/finish";
        String ingest = "/api/agents/{agentId}/runs/{runId}/vanessa/scenarios";
        String token = "X-OneQA-Agent-Token";
        String scenario = """
            {"externalId":"claimed-1","featureName":"Feature","scenarioName":"Test",
             "status":"PASSED","steps":[],"artifacts":[]}
            """;
        String passed = """
            {"status":"PASSED"}
            """;

        mvc.perform(post(claim, agent.id())).andExpect(status().isForbidden());
        mvc.perform(post(claim, outsider.id()).header(token, outsider.token()))
            .andExpect(status().isNoContent());
        mvc.perform(post(claim, agent.id()).header(token, agent.token())
            .param("projectId", UUID.randomUUID().toString())).andExpect(status().isNoContent());
        for (int attempt = 0; attempt < 2; attempt++) {
            mvc.perform(post(claim, agent.id()).header(token, agent.token())
                .param("projectId", project.toString()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.runId").value(run.toString()))
                .andExpect(jsonPath("$.projectId").value(project.toString()));
        }
        mvc.perform(post(claim, peer.id()).header(token, peer.token()))
            .andExpect(status().isNoContent());
        assertFalse(runs.transition(org, workspace, project, run, ExecutionService.Status.PASSED));
        mvc.perform(post(ingest, peer.id(), run).header(token, peer.token())
            .contentType(MediaType.APPLICATION_JSON).content(scenario)).andExpect(status().isForbidden());
        mvc.perform(post(finish, peer.id(), run).header(token, peer.token())
            .contentType(MediaType.APPLICATION_JSON).content(passed)).andExpect(status().isConflict());
        for (int attempt = 0; attempt < 2; attempt++) {
            mvc.perform(post(ingest, agent.id(), run).header(token, agent.token())
                .contentType(MediaType.APPLICATION_JSON).content(scenario)).andExpect(status().isCreated());
        }
        for (int attempt = 0; attempt < 2; attempt++) {
            mvc.perform(post(finish, agent.id(), run).header(token, agent.token())
                .contentType(MediaType.APPLICATION_JSON).content(passed)).andExpect(status().isNoContent());
        }

        mvc.perform(get(history, org, workspace, project).with(operator))
            .andExpect(status().isOk()).andExpect(jsonPath("$[0].status").value("PASSED"));
        String scenarios = history + "/{run}/vanessa/scenarios";
        var report = mvc.perform(get(scenarios, org, workspace, project, run).with(operator))
            .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(1)).andReturn();
        String scenarioId = json.readTree(report.getResponse().getContentAsByteArray()).get(0).get("id").asText();
        mvc.perform(get(scenarios + "/{scenario}", org, workspace, project, run, scenarioId).with(operator))
            .andExpect(status().isOk()).andExpect(jsonPath("$.scenario.externalId").value("claimed-1"));
    }

    @Test
    void readRequiresMembership() throws Exception {
        UUID orgId = workspaces.createOrganization("VA view " + UUID.randomUUID());
        UUID workspace = workspaces.createWorkspace(orgId, "Main");
        UUID project = projects.create(orgId, workspace, "Tests", null);
        UUID run = runs.queue(orgId, workspace, project);
        UUID member = access.createUser(UUID.randomUUID() + "@example.test");
        access.addMember(orgId, member, Role.MEMBER);
        String url = "/api/organizations/{org}/workspaces/{ws}/projects/{project}/runs/{run}/vanessa/scenarios";
        mvc.perform(get(url, orgId, workspace, project, run)).andExpect(status().isUnauthorized());
        mvc.perform(get(url, orgId, workspace, project, run)
            .with(jwt().jwt(t -> t.subject(member.toString())))).andExpect(status().isOk());
        mvc.perform(get(url, UUID.randomUUID(), workspace, project, run)
            .with(jwt().jwt(t -> t.subject(member.toString())))).andExpect(status().isForbidden());
    }
}
