package io.oneqa.vanessa;

import static org.junit.jupiter.api.Assertions.*;

import io.oneqa.agent.AgentService;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.openqa.selenium.chrome.ChromeDriver;
import org.openqa.selenium.chrome.ChromeDriverService;
import org.openqa.selenium.chrome.ChromeOptions;

final class BrowserTestSupport {
    private BrowserTestSupport() {}

    static ChromeDriver chrome(Path downloads) {
        Path executable = Path.of(System.getenv("CHROMEWEBDRIVER"),
            System.getProperty("os.name").startsWith("Windows") ? "chromedriver.exe" : "chromedriver");
        var service = new ChromeDriverService.Builder().usingDriverExecutable(executable.toFile()).build();
        var options = new ChromeOptions().addArguments("--headless", "--window-size=1360,960",
            "--disable-dev-shm-usage", "--disable-background-networking", "--no-first-run");
        options.setExperimentalOption("prefs", Map.of("download.default_directory", downloads.toString(),
            "download.prompt_for_download", false));
        return new ChromeDriver(service, options);
    }

    static void runDemo(int port, UUID project, AgentService.Registration agent, Path temp) throws Exception {
        String python = System.getProperty("oneqa.python", System.getProperty("os.name").startsWith("Windows")
            ? "python" : "python3");
        Path scripts = Path.of("../agent").toAbsolutePath().normalize();
        var builder = new ProcessBuilder(python, "-B", scripts.resolve("worker.py").toString(),
            "--url", "http://127.0.0.1:" + port, "--agent-id", agent.id().toString(),
            "--project-id", project.toString(), "--state-dir", temp.toString(),
            "--report-format", "allure", "--upload-attachments", "--timeout", "15",
            "--", python, scripts.resolve("examples/allure_demo.py").toString());
        builder.environment().remove("ONEQA_TEST_PASSWORD");
        builder.environment().remove("DB_PASSWORD");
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
    }
}
