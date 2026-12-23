package io.oneqa.vanessa;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

class VanessaDiagnosisServiceTest {
    private final ObjectMapper json = new ObjectMapper();

    @Test
    void limitsProviderInputAndRejectsUnknownEvidenceIds() throws IOException {
        var request = new AtomicReference<byte[]>();
        var citation = new AtomicReference<>("step-2");
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/chat", exchange -> {
            try (exchange) {
                request.set(exchange.getRequestBody().readAllBytes());
                var reply = Map.of("summary", "Failed assertion", "nextChecks", List.of("Verify the expected total"),
                    "hypotheses", List.of(Map.of("explanation", "Unexpected total",
                        "evidenceIds", List.of(citation.get()))));
                byte[] body = json.writeValueAsBytes(Map.of("message", Map.of("content", json.writeValueAsString(reply))));
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
            }
        });
        server.start();
        try {
            var service = new VanessaDiagnosisService(json, "http://127.0.0.1:" + server.getAddress().getPort(), "test");
            var failure = new VanessaResultService.Step(2, "Check total", VanessaResultService.Status.FAILED,
                10L, "Expected 100, got 50");
            var passed = new VanessaResultService.Step(1, "Passed setup", VanessaResultService.Status.PASSED, 10L, null);
            var details = details(VanessaResultService.Status.FAILED, List.of(passed, failure));
            assertEquals(List.of("step-2"), service.diagnose(details).hypotheses().getFirst().evidenceIds());
            var evidence = json.readTree(json.readTree(request.get()).path("messages").get(1).path("content").asText());
            assertEquals(1, evidence.size());
            assertEquals("Expected 100, got 50", evidence.get(0).path("error").asText());
            assertFalse(evidence.toString().contains("secret-artifact-path"));

            citation.set("unknown");
            assertEquals(HttpStatus.BAD_GATEWAY,
                assertThrows(ResponseStatusException.class, () -> service.diagnose(details)).getStatusCode());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void handlesMissingEvidenceDisabledModelAndNonFailure() {
        var service = new VanessaDiagnosisService(json, "", "");
        assertTrue(service.diagnose(details(VanessaResultService.Status.FAILED, List.of())).hypotheses().isEmpty());
        var step = new VanessaResultService.Step(0, "Failed", VanessaResultService.Status.FAILED, null, null);
        assertEquals(HttpStatus.SERVICE_UNAVAILABLE, assertThrows(ResponseStatusException.class,
            () -> service.diagnose(details(VanessaResultService.Status.FAILED, List.of(step)))).getStatusCode());
        assertEquals(HttpStatus.CONFLICT, assertThrows(ResponseStatusException.class,
            () -> service.diagnose(details(VanessaResultService.Status.PASSED, List.of()))).getStatusCode());
    }

    private static VanessaResultService.ScenarioDetails details(VanessaResultService.Status status,
                                                                 List<VanessaResultService.Step> steps) {
        return new VanessaResultService.ScenarioDetails(
            new VanessaResultService.ScenarioSummary(UUID.randomUUID(), "external", "Feature", "Scenario", status, null),
            steps, List.of(new VanessaResultService.ArtifactView(UUID.randomUUID(),
                VanessaResultService.ArtifactKind.LOG, "secret-artifact-path", 42)));
    }
}
