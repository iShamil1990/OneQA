package io.oneqa.vanessa;

import io.oneqa.agent.AgentService;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
class VanessaArtifactService {
    static final int MAX_BYTES = 2 * 1024 * 1024;
    private static final int MAX_PER_RUN = 16 * 1024 * 1024;
    private static final byte[] PNG = {(byte) 0x89, 'P', 'N', 'G', 13, 10, 26, 10};
    private static final byte[] JPEG = {(byte) 0xff, (byte) 0xd8, (byte) 0xff};
    private final AgentService agents;
    private final JdbcTemplate jdbc;

    VanessaArtifactService(AgentService agents, JdbcTemplate jdbc) {
        this.agents = agents;
        this.jdbc = jdbc;
    }

    @Transactional
    public void store(UUID agentId, String token, UUID runId, UUID scenarioId, UUID artifactId, byte[] bytes) {
        if (bytes.length > MAX_BYTES) throw new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE);
        // Serialize the budget check and insert with other uploads, revocation and completion.
        agents.lockRunForReport(agentId, token, runId, AgentService.ReportType.ARTIFACT);
        var target = jdbc.query("""
            SELECT a.kind, a.content FROM vanessa_artifacts a
            JOIN vanessa_scenarios s ON s.id = a.scenario_id
            WHERE a.id = ? AND s.id = ? AND s.run_id = ? AND s.agent_id = ?
            """, (rs, row) -> new File(rs.getString("kind"), rs.getBytes("content")),
            artifactId, scenarioId, runId, agentId).stream().findFirst()
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        if (target.bytes() != null) {
            if (!Arrays.equals(target.bytes(), bytes)) throw new ResponseStatusException(HttpStatus.CONFLICT);
            return;
        }
        if (bytes.length == 0) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        new File(target.kind(), bytes).validate();
        long used = jdbc.queryForObject("""
            SELECT COALESCE(SUM(octet_length(a.content)), 0) FROM vanessa_artifacts a
            JOIN vanessa_scenarios s ON s.id = a.scenario_id WHERE s.run_id = ?
            """, Long.class, runId);
        if (used + bytes.length > MAX_PER_RUN) throw new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE);
        jdbc.update("UPDATE vanessa_artifacts SET content = ? WHERE id = ?", bytes, artifactId);
    }

    @Transactional(readOnly = true)
    public File download(UUID org, UUID workspace, UUID project, UUID run, UUID scenario, UUID artifact) {
        return jdbc.query("""
            SELECT a.kind, a.content FROM vanessa_artifacts a
            JOIN vanessa_scenarios s ON s.id = a.scenario_id
            JOIN execution_runs r ON r.id = s.run_id
            WHERE r.organization_id = ? AND r.workspace_id = ? AND r.project_id = ? AND r.id = ?
              AND s.id = ? AND a.id = ? AND a.content IS NOT NULL
            """, (rs, row) -> new File(rs.getString("kind"), rs.getBytes("content")),
            org, workspace, project, run, scenario, artifact).stream().findFirst()
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
    }

    record File(String kind, byte[] bytes) {
        void validate() {
            if ("LOG".equals(kind)) {
                try {
                    StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes));
                    return;
                } catch (CharacterCodingException ex) {
                    throw new ResponseStatusException(HttpStatus.UNSUPPORTED_MEDIA_TYPE);
                }
            }
            extension();
        }

        String extension() {
            if ("LOG".equals(kind)) return ".txt";
            if ("SCREENSHOT".equals(kind)) {
                if (Arrays.equals(PNG, Arrays.copyOf(bytes, PNG.length))) return ".png";
                if (Arrays.equals(JPEG, Arrays.copyOf(bytes, JPEG.length))) return ".jpg";
            }
            throw new ResponseStatusException(HttpStatus.UNSUPPORTED_MEDIA_TYPE);
        }
    }
}
