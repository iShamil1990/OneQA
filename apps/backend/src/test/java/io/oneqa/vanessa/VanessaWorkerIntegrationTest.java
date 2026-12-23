package io.oneqa.vanessa;

import static org.hamcrest.Matchers.startsWith;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.oneqa.agent.AgentService;
import io.oneqa.bootstrap.OneQaApplication;
import io.oneqa.execution.ExecutionService;
import io.oneqa.project.ProjectService;
import io.oneqa.workspace.OrganizationAccessService;
import io.oneqa.workspace.WorkspaceService;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest(classes = OneQaApplication.class, webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = "server.address=127.0.0.1")
@AutoConfigureMockMvc
class VanessaWorkerIntegrationTest {
    @Autowired AgentService agents;
    @Autowired ExecutionService runs;
    @Autowired WorkspaceService workspaces;
    @Autowired ProjectService projects;
    @Autowired OrganizationAccessService access;
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @LocalServerPort int port;
    @TempDir Path temp;

    private static final String TOKEN = "X-OneQA-Agent-Token";
    private UUID org, workspace, project, run, member;
    private AgentService.Registration agent;
    private String history, ingest;

    @BeforeEach
    void prepare() {
        org = workspaces.createOrganization("Worker " + UUID.randomUUID());
        workspace = workspaces.createWorkspace(org, "Main");
        project = projects.create(org, workspace, "Orders", null);
        member = access.createUser(UUID.randomUUID() + "@example.test");
        access.addMember(org, member, OrganizationAccessService.Role.MEMBER);
        run = runs.queue(org, workspace, project);
        agent = agents.register(org, "worker", List.of("vanessa"));
        history = "/api/organizations/" + org + "/workspaces/" + workspace + "/projects/" + project + "/runs";
        ingest = "/api/agents/" + agent.id() + "/runs/" + run + "/vanessa/scenarios";
    }

    @Test
    void workerPostsAllureToRunningBackendAndMemberDownloadsEvidence() throws Exception {
        String python = System.getProperty("oneqa.python", System.getProperty("os.name").startsWith("Windows")
            ? "python" : "python3");
        Path scripts = Path.of("../agent").toAbsolutePath().normalize();
        var builder = new ProcessBuilder(python, "-B", scripts.resolve("worker.py").toString(),
            "--url", "http://127.0.0.1:" + port, "--agent-id", agent.id().toString(),
            "--project-id", project.toString(), "--state-dir", temp.toString(),
            "--report-format", "allure", "--upload-attachments", "--timeout", "15",
            "--", python, scripts.resolve("examples/allure_demo.py").toString());
        builder.environment().put("ONEQA_AGENT_TOKEN", agent.token());
        Path log = temp.resolve("worker.log");
        Process process = builder.redirectErrorStream(true).redirectOutput(log.toFile()).start();
        try {
            assertTrue(process.waitFor(45, TimeUnit.SECONDS), "Worker timed out");
            assertEquals(0, process.exitValue(), () -> "Worker failed, see its test log");
        } finally {
            if (process.isAlive()) process.destroyForcibly();
        }
        assertFalse(Files.readString(log).contains(agent.token()));
        var reader = jwt().jwt(t -> t.subject(member.toString()));
        mvc.perform(get(history).with(reader)).andExpect(status().isOk())
            .andExpect(jsonPath("$[0].status").value("FAILED"));
        String scenarios = history + "/" + run + "/vanessa/scenarios";
        var list = mvc.perform(get(scenarios).with(reader)).andExpect(status().isOk())
            .andExpect(jsonPath("$.length()").value(2))
            .andExpect(jsonPath("$[0].status").value("PASSED"))
            .andExpect(jsonPath("$[1].featureName").value("Заказ клиента"))
            .andExpect(jsonPath("$[1].status").value("FAILED")).andReturn();
        String path = scenarios + "/" + json.readTree(list.getResponse().getContentAsByteArray()).get(1).get("id").asText();
        var result = mvc.perform(get(path).with(reader)).andExpect(status().isOk())
            .andExpect(jsonPath("$.steps[0].text").value("[Before] Подключение клиента"))
            .andExpect(jsonPath("$.steps[2].durationMs").value(275))
            .andExpect(jsonPath("$.steps[2].errorMessage").value("Получено 90"))
            .andExpect(jsonPath("$.artifacts.length()").value(2))
            .andExpect(jsonPath("$.artifacts[0].kind").value("LOG"))
            .andExpect(jsonPath("$.artifacts[1].kind").value("SCREENSHOT"))
            .andExpect(jsonPath("$.artifacts[0].content").doesNotExist()).andReturn();
        for (JsonNode artifact : json.readTree(result.getResponse().getContentAsByteArray()).get("artifacts")) {
            String id = artifact.get("id").asText();
            String url = path + "/artifacts/" + id;
            byte[] expected = Files.readAllBytes(temp.resolve(run.toString()).resolve("allure-results")
                .resolve(artifact.get("reference").asText()));
            assertEquals(expected.length, artifact.get("sizeBytes").asInt());
            mvc.perform(get(url).with(reader)).andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(header().string("Content-Disposition", startsWith("attachment")))
                .andExpect(content().contentType(MediaType.APPLICATION_OCTET_STREAM))
                .andExpect(content().bytes(expected));
            mvc.perform(get(url)).andExpect(status().isUnauthorized());
            mvc.perform(get(url).with(jwt().jwt(t -> t.subject(UUID.randomUUID().toString()))))
                .andExpect(status().isForbidden());
            for (UUID scope : List.of(workspace, project, run)) {
                mvc.perform(get(url.replace(scope.toString(), UUID.randomUUID().toString())).with(reader))
                    .andExpect(status().isNotFound());
            }
        }
    }

    private JsonNode report(List<VanessaResultService.Artifact> artifacts) throws Exception {
        var scenario = new VanessaResultService.Scenario("case", "Feature", "Test",
            VanessaResultService.Status.FAILED, null, List.of(), artifacts);
        var response = mvc.perform(post(ingest).header(TOKEN, agent.token())
            .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsBytes(scenario)))
            .andExpect(status().isCreated()).andReturn().getResponse();
        return json.readTree(response.getContentAsByteArray());
    }

    @Test
    void onlyAssignedAgentCanWriteOnceAndOnlyWhileRunning() throws Exception {
        agents.claim(agent.id(), agent.token(), project);
        var log = new VanessaResultService.Artifact(VanessaResultService.ArtifactKind.LOG, "one.txt");
        JsonNode result = report(List.of(log));
        String id = result.get("artifacts").get(0).get("id").asText();
        String scenario = result.get("id").asText();
        String suffix = "/" + scenario + "/artifacts/" + id;
        String upload = ingest + suffix;
        String read = history + "/" + run + "/vanessa/scenarios" + suffix;
        var reader = jwt().jwt(t -> t.subject(member.toString()));
        byte[] bytes = "first log".getBytes(StandardCharsets.UTF_8);
        var binary = MediaType.APPLICATION_OCTET_STREAM;
        mvc.perform(get(read).with(reader)).andExpect(status().isNotFound());
        mvc.perform(post(upload).contentType(binary).content(bytes)).andExpect(status().isForbidden());
        mvc.perform(post(upload).header(TOKEN, "wrong").contentType(binary).content(bytes))
            .andExpect(status().isForbidden());
        var other = workspaces.createOrganization("Other " + UUID.randomUUID());
        access.addMember(other, member, OrganizationAccessService.Role.MEMBER);
        for (UUID tenant : List.of(org, other)) {
            var peer = agents.register(tenant, "peer", List.of("vanessa"));
            mvc.perform(post(upload.replace(agent.id().toString(), peer.id().toString()))
                .header(TOKEN, peer.token()).contentType(binary).content(bytes)).andExpect(status().isForbidden());
        }
        mvc.perform(post(upload.replace(scenario, UUID.randomUUID().toString()))
            .header(TOKEN, agent.token()).contentType(binary).content(bytes)).andExpect(status().isNotFound());
        mvc.perform(post(upload).header(TOKEN, agent.token()).contentType(binary).content(new byte[]{(byte) 0xff}))
            .andExpect(status().isUnsupportedMediaType());
        mvc.perform(post(upload).header(TOKEN, agent.token()).contentType(binary)
            .content(new byte[VanessaArtifactService.MAX_BYTES + 1])).andExpect(status().is(413));
        for (int i = 0; i < 2; i++) {
            mvc.perform(post(upload).header(TOKEN, agent.token()).contentType(binary).content(bytes))
                .andExpect(status().isNoContent());
        }
        var replay = report(List.of(log)).get("artifacts").get(0);
        assertEquals(id, replay.get("id").asText());
        assertEquals(bytes.length, replay.get("sizeBytes").asInt());
        mvc.perform(post(upload).header(TOKEN, agent.token()).contentType(binary).content("different"))
            .andExpect(status().isConflict());
        assertTrue(agents.finish(agent.id(), agent.token(), run, "FAILED"));
        mvc.perform(post(upload).header(TOKEN, agent.token()).contentType(binary).content(bytes))
            .andExpect(status().isForbidden());
        mvc.perform(get(read.replace(org.toString(), other.toString())).with(reader)).andExpect(status().isNotFound());
        mvc.perform(get(read.replace(scenario, UUID.randomUUID().toString())).with(reader)).andExpect(status().isNotFound());
        mvc.perform(get(read).with(reader)).andExpect(status().isOk()).andExpect(content().bytes(bytes));
    }

    @Test
    void manualRunAcceptsReferencesButRequiresAssignmentForBytes() throws Exception {
        assertTrue(runs.transition(org, workspace, project, run, ExecutionService.Status.RUNNING));
        var result = report(List.of(new VanessaResultService.Artifact(VanessaResultService.ArtifactKind.LOG, "one.txt")));
        mvc.perform(post(ingest + "/{scenario}/artifacts/{id}", result.get("id").asText(),
            result.get("artifacts").get(0).get("id").asText()).header(TOKEN, agent.token())
            .contentType(MediaType.APPLICATION_OCTET_STREAM).content("private")).andExpect(status().isForbidden());
        assertTrue(agents.revoke(org, agent.id()));
        mvc.perform(post(ingest).header(TOKEN, agent.token()).contentType(MediaType.APPLICATION_JSON)
            .content("""
                {"externalId":"revoked","featureName":"F","scenarioName":"Case","status":"PASSED",
                 "steps":[],"artifacts":[]}
                """)).andExpect(status().isForbidden());
    }

    @Test
    void enforcesRunBudgetAndRevocation() throws Exception {
        agents.claim(agent.id(), agent.token(), project);
        var logs = new ArrayList<VanessaResultService.Artifact>();
        for (int i = 0; i < 9; i++) {
            logs.add(new VanessaResultService.Artifact(VanessaResultService.ArtifactKind.LOG, i + ".log"));
        }
        var result = report(logs);
        String url = ingest + "/" + result.get("id").asText() + "/artifacts/{id}";
        byte[] data = new byte[VanessaArtifactService.MAX_BYTES];
        for (int i = 0; i < logs.size(); i++) {
            String id = result.get("artifacts").get(i).get("id").asText();
            mvc.perform(post(url, id).header(TOKEN, agent.token())
                .contentType(MediaType.APPLICATION_OCTET_STREAM).content(data))
                .andExpect(status().is(i < 8 ? 204 : 413));
        }
        assertTrue(agents.revoke(org, agent.id()));
        mvc.perform(post(url, result.get("artifacts").get(0).get("id").asText())
            .header(TOKEN, agent.token()).contentType(MediaType.APPLICATION_OCTET_STREAM).content(data))
            .andExpect(status().isForbidden());
    }
}
