package io.oneqa.agent;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.OffsetDateTime;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class AgentService {
    private static final SecureRandom RANDOM = new SecureRandom();
    private final JdbcTemplate jdbc;

    public AgentService(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    @Transactional
    public Registration register(UUID organizationId, String name, List<String> capabilities) {
        if (name == null || name.isBlank() || name.trim().length() > 160)
            throw new IllegalArgumentException("Agent name must be 1..160 characters");
        String normalized = encodeCapabilities(capabilities);
        byte[] secret = new byte[32];
        RANDOM.nextBytes(secret);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(secret);
        UUID id = UUID.randomUUID();
        jdbc.update("""
            INSERT INTO agents(id, organization_id, name, capabilities, token_hash)
            VALUES (?, ?, ?, ?, ?)
            """, id, organizationId, name.trim(), normalized, sha256(token));
        return new Registration(id, token);
    }

    @Transactional(readOnly = true)
    public List<AgentView> list(UUID organizationId) {
        return jdbc.query("""
            SELECT id, name, capabilities, registered_at, last_seen_at, revoked_at
            FROM agents WHERE organization_id = ? ORDER BY registered_at DESC, id DESC
            """, (rs, row) -> new AgentView(rs.getObject("id", UUID.class),
                rs.getString("name"), decodeCapabilities(rs.getString("capabilities")),
                rs.getObject("registered_at", OffsetDateTime.class),
                rs.getObject("last_seen_at", OffsetDateTime.class),
                rs.getObject("revoked_at", OffsetDateTime.class)), organizationId);
    }

    @Transactional
    public boolean heartbeat(UUID agentId, String bearerToken) {
        if (agentId == null || bearerToken == null || bearerToken.isBlank()) return false;
        return jdbc.update("""
            UPDATE agents SET last_seen_at = now()
            WHERE id = ? AND token_hash = ? AND revoked_at IS NULL
            """, agentId, sha256(bearerToken)) == 1;
    }

    @Transactional
    public boolean revoke(UUID organizationId, UUID agentId) {
        return jdbc.update("""
            UPDATE agents SET revoked_at = now() WHERE organization_id = ?
            AND id = ? AND revoked_at IS NULL
            """, organizationId, agentId) == 1;
    }

    @Transactional
    public List<Assignment> claim(UUID agentId, String token, UUID projectId) {
        UUID organizationId = authenticateForDispatch(agentId, token);
        List<Assignment> current = jdbc.query("""
            SELECT id, project_id FROM execution_runs
            WHERE agent_id = ? AND status = 'RUNNING'
            """, (rs, row) -> new Assignment(rs.getObject("id", UUID.class),
                rs.getObject("project_id", UUID.class)), agentId);
        if (!current.isEmpty()) {
            return projectId == null || projectId.equals(current.getFirst().projectId())
                ? current : List.of();
        }

        return jdbc.query("""
            WITH next_run AS (
                SELECT id FROM execution_runs
                WHERE organization_id = ? AND status = 'QUEUED'
                  AND (CAST(? AS uuid) IS NULL OR project_id = ?)
                ORDER BY created_at, id LIMIT 1 FOR UPDATE SKIP LOCKED
            )
            UPDATE execution_runs r SET agent_id = ?, status = 'RUNNING', started_at = now()
            FROM next_run WHERE r.id = next_run.id
            RETURNING r.id, r.project_id
            """, (rs, row) -> new Assignment(rs.getObject("id", UUID.class),
                rs.getObject("project_id", UUID.class)), organizationId, projectId, projectId, agentId);
    }

    @Transactional
    public boolean finish(UUID agentId, String token, UUID runId, String status) {
        authenticateForDispatch(agentId, token);
        if (!"PASSED".equals(status) && !"FAILED".equals(status))
            throw new IllegalArgumentException("Agent result must be PASSED or FAILED");

        int updated = jdbc.update("""
            UPDATE execution_runs SET status = ?, finished_at = now()
            WHERE id = ? AND agent_id = ? AND status = 'RUNNING'
            """, status, runId, agentId);
        return updated == 1 || Boolean.TRUE.equals(jdbc.queryForObject("""
            SELECT EXISTS (
                SELECT 1 FROM execution_runs WHERE id = ? AND agent_id = ? AND status = ?
            )
            """, Boolean.class, runId, agentId, status));
    }

    public enum ReportType { SCENARIO, ARTIFACT }

    /** Lock in the same order as finish, keeping the run open until the write commits. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void lockRunForReport(UUID agentId, String token, UUID runId, ReportType type) {
        // Preserve the original normalized JSON API for manually started runs.
        // File bytes always require an explicit Vanessa worker assignment.
        boolean allowManual = type == ReportType.SCENARIO;
        UUID organizationId = lockAgent(agentId, token, !allowManual);
        if (jdbc.query("""
            SELECT id FROM execution_runs
            WHERE id = ? AND organization_id = ? AND status = 'RUNNING'
              AND (agent_id = ? OR (? AND agent_id IS NULL))
            FOR UPDATE
            """, (rs, row) -> rs.getObject("id", UUID.class), runId, organizationId, agentId, allowManual).isEmpty()) {
            throw new SecurityException("Active assignment required");
        }
    }

    private UUID authenticateForDispatch(UUID agentId, String token) {
        return lockAgent(agentId, token, true);
    }

    private UUID lockAgent(UUID agentId, String token, boolean requireVanessa) {
        if (token == null || token.isBlank()) throw new SecurityException("Agent token required");
        return jdbc.query("""
            SELECT organization_id FROM agents WHERE id = ? AND token_hash = ?
              AND revoked_at IS NULL AND (NOT ? OR 'vanessa' = ANY(string_to_array(capabilities, ',')))
            FOR UPDATE
            """, (rs, row) -> rs.getObject("organization_id", UUID.class), agentId, sha256(token), requireVanessa)
            .stream().findFirst().orElseThrow(() -> new SecurityException("Agent not authorized for dispatch"));
    }

    public record Assignment(UUID runId, UUID projectId) {}

    private static String encodeCapabilities(List<String> capabilities) {
        if (capabilities == null) throw new IllegalArgumentException("Capabilities required");
        if (capabilities.size() > 32) throw new IllegalArgumentException("Too many capabilities");
        for (String capability : capabilities) {
            if (capability == null || !capability.matches("[a-zA-Z0-9._-]{1,64}"))
                throw new IllegalArgumentException("Invalid capability");
        }
        return String.join(",", capabilities.stream().distinct().sorted().toList());
    }

    private static List<String> decodeCapabilities(String encoded) {
        return encoded.isEmpty() ? List.of() : List.of(encoded.split(","));
    }

    private static String sha256(String token) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                .digest(token.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException ex) { throw new IllegalStateException(ex); }
    }

    public record Registration(UUID id, String token) {}
    public record AgentView(UUID id, String name, List<String> capabilities,
                            OffsetDateTime registeredAt, OffsetDateTime lastSeenAt,
                            OffsetDateTime revokedAt) {}
}
