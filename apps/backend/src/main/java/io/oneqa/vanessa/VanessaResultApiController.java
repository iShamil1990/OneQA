package io.oneqa.vanessa;

import io.oneqa.workspace.OrganizationAccessService;
import io.oneqa.workspace.OrganizationAccessService.Permission;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.util.List;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
public class VanessaResultApiController {
    private final VanessaResultService results;
    private final OrganizationAccessService access;
    private final VanessaDiagnosisService diagnosis;
    private final VanessaArtifactService artifacts;

    public VanessaResultApiController(VanessaResultService results, OrganizationAccessService access,
                                     VanessaDiagnosisService diagnosis, VanessaArtifactService artifacts) {
        this.results = results;
        this.access = access;
        this.diagnosis = diagnosis;
        this.artifacts = artifacts;
    }

    @PostMapping("/api/agents/{agentId}/runs/{runId}/vanessa/scenarios")
    @ResponseStatus(HttpStatus.CREATED)
    public VanessaResultService.Ingested ingest(@PathVariable UUID agentId, @PathVariable UUID runId,
            @RequestHeader(value = "X-OneQA-Agent-Token", required = false) String token,
            @RequestBody VanessaResultService.Scenario scenario) {
        return results.ingest(agentId, token, runId, scenario);
    }

    @GetMapping("/api/organizations/{organizationId}/workspaces/{workspaceId}/projects/{projectId}/runs/{runId}/vanessa/scenarios")
    public List<VanessaResultService.ScenarioSummary> list(
            @PathVariable UUID organizationId, @PathVariable UUID workspaceId,
            @PathVariable UUID projectId, @PathVariable UUID runId,
            @AuthenticationPrincipal Jwt jwt) {
        requireReadAccess(organizationId, jwt);
        return results.list(organizationId, workspaceId, projectId, runId);
    }

    @GetMapping("/api/organizations/{organizationId}/workspaces/{workspaceId}/projects/{projectId}/runs/{runId}/vanessa/scenarios/{scenarioId}")
    public ResponseEntity<VanessaResultService.ScenarioDetails> details(
            @PathVariable UUID organizationId, @PathVariable UUID workspaceId,
            @PathVariable UUID projectId, @PathVariable UUID runId,
            @PathVariable UUID scenarioId, @AuthenticationPrincipal Jwt jwt) {
        requireReadAccess(organizationId, jwt);
        return ResponseEntity.of(results.details(organizationId, workspaceId, projectId, runId, scenarioId));
    }

    @PostMapping("/api/organizations/{organizationId}/workspaces/{workspaceId}/projects/{projectId}/runs/{runId}/vanessa/scenarios/{scenarioId}/diagnosis")
    public VanessaDiagnosisService.Diagnosis diagnose(
            @PathVariable UUID organizationId, @PathVariable UUID workspaceId,
            @PathVariable UUID projectId, @PathVariable UUID runId,
            @PathVariable UUID scenarioId, @AuthenticationPrincipal Jwt jwt) {
        access.requirePermission(organizationId, userId(jwt), Permission.MANAGE_WORKSPACES);
        var details = results.details(organizationId, workspaceId, projectId, runId, scenarioId)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        return diagnosis.diagnose(details);
    }

    @PostMapping(value = "/api/agents/{agentId}/runs/{runId}/vanessa/scenarios/{scenarioId}/artifacts/{artifactId}",
                 consumes = MediaType.APPLICATION_OCTET_STREAM_VALUE)
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void upload(@PathVariable UUID agentId, @PathVariable UUID runId,
            @PathVariable UUID scenarioId, @PathVariable UUID artifactId,
            @RequestHeader(value = "X-OneQA-Agent-Token", required = false) String token,
            HttpServletRequest request) throws IOException {
        if (token == null || token.isBlank()) throw new SecurityException("Agent token required");
        if (request.getContentLengthLong() > VanessaArtifactService.MAX_BYTES)
            throw new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE);
        // Bound chunked requests as well. Never wait for the client under a database lock.
        byte[] bytes = request.getInputStream().readNBytes(VanessaArtifactService.MAX_BYTES + 1);
        artifacts.store(agentId, token, runId, scenarioId, artifactId, bytes);
    }

    @GetMapping("/api/organizations/{organizationId}/workspaces/{workspaceId}/projects/{projectId}"
        + "/runs/{runId}/vanessa/scenarios/{scenarioId}/artifacts/{artifactId}")
    public ResponseEntity<byte[]> download(
            @PathVariable UUID organizationId, @PathVariable UUID workspaceId,
            @PathVariable UUID projectId, @PathVariable UUID runId,
            @PathVariable UUID scenarioId, @PathVariable UUID artifactId,
            @AuthenticationPrincipal Jwt jwt) {
        requireReadAccess(organizationId, jwt);
        var file = artifacts.download(organizationId, workspaceId, projectId, runId, scenarioId, artifactId);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
            .contentType(MediaType.APPLICATION_OCTET_STREAM)
            .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment()
                .filename("oneqa-" + artifactId + file.extension()).build().toString())
            .body(file.bytes());
    }

    private void requireReadAccess(UUID organizationId, Jwt jwt) {
        access.requirePermission(organizationId, userId(jwt), Permission.VIEW_WORKSPACES);
    }

    private static UUID userId(Jwt jwt) {
        if (jwt == null) throw new SecurityException("Authentication required");
        UUID user;
        try { user = UUID.fromString(jwt.getSubject()); }
        catch (IllegalArgumentException ex) { throw new SecurityException("Invalid user subject", ex); }
        return user;
    }
}
