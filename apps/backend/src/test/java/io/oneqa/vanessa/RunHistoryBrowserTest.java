package io.oneqa.vanessa;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.when;
import static org.openqa.selenium.support.ui.ExpectedConditions.*;

import io.oneqa.agent.AgentService;
import io.oneqa.bootstrap.OneQaApplication;
import io.oneqa.execution.ExecutionService;
import io.oneqa.project.ProjectService;
import io.oneqa.workspace.OrganizationAccessService;
import io.oneqa.workspace.WorkspaceService;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import org.openqa.selenium.By;
import org.openqa.selenium.Dimension;
import org.openqa.selenium.chrome.ChromeDriver;
import org.openqa.selenium.chrome.ChromeDriverService;
import org.openqa.selenium.chrome.ChromeOptions;
import org.openqa.selenium.support.ui.Select;
import org.openqa.selenium.support.ui.WebDriverWait;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

@SpringBootTest(classes = OneQaApplication.class, webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = "server.address=127.0.0.1")
@EnabledIfEnvironmentVariable(named = "CHROMEWEBDRIVER", matches = ".+")
class RunHistoryBrowserTest {
    @Autowired AgentService agents;
    @Autowired ExecutionService runs;
    @Autowired WorkspaceService workspaces;
    @Autowired ProjectService projects;
    @Autowired OrganizationAccessService access;
    @Autowired VanessaResultService results;
    @Autowired VanessaArtifactService artifacts;
    @MockitoBean JwtDecoder decoder;
    @LocalServerPort int port;
    @TempDir Path downloads;

    @Test
    void picksProjectsByRoleAndDownloadsRealEvidence() throws Exception {
        UUID user = access.createUser(UUID.randomUUID() + "@example.test");
        when(decoder.decode("browser-test")).thenReturn(Jwt.withTokenValue("browser-test")
            .header("alg", "test").subject(user.toString()).build());
        UUID org = workspaces.createOrganization("A " + UUID.randomUUID());
        UUID team = workspaces.createWorkspace(org, "QA");
        UUID project = projects.create(org, team, "ERP", null);
        access.addMember(org, user, OrganizationAccessService.Role.ADMIN);
        UUID other = workspaces.createOrganization("B " + UUID.randomUUID());
        projects.create(other, workspaces.createWorkspace(other, "QA"), "Payroll", null);
        access.addMember(other, user, OrganizationAccessService.Role.MEMBER);

        UUID run = runs.queue(org, team, project);
        var agent = agents.register(org, "agent", List.of("vanessa"));
        agents.claim(agent.id(), agent.token(), project);
        var failed = VanessaResultService.Status.FAILED;
        var step = new VanessaResultService.Step(0, "Проверка суммы", failed, 275L, "Получено 90");
        var log = new VanessaResultService.Artifact(VanessaResultService.ArtifactKind.LOG, "test.log");
        var ref = new VanessaResultService.Artifact(VanessaResultService.ArtifactKind.OTHER, "<img src=x>");
        var saved = results.ingest(agent.id(), agent.token(), run,
            new VanessaResultService.Scenario("case", "Заказ клиента", "Сумма заказа",
                failed, "Ошибка", List.of(step), List.of(log, ref)));
        UUID file = saved.artifacts().getFirst().id();
        byte[] content = "Ожидалось 100".getBytes(StandardCharsets.UTF_8);
        artifacts.store(agent.id(), agent.token(), run, saved.id(), file, content);
        agents.finish(agent.id(), agent.token(), run, "FAILED");

        Path executable = Path.of(System.getenv("CHROMEWEBDRIVER"),
            System.getProperty("os.name").startsWith("Windows") ? "chromedriver.exe" : "chromedriver");
        var service = new ChromeDriverService.Builder().usingDriverExecutable(executable.toFile()).build();
        var options = new ChromeOptions().addArguments("--headless", "--window-size=1360,960",
            "--disable-dev-shm-usage", "--disable-background-networking", "--no-first-run");
        options.setExperimentalOption("prefs", Map.of("download.default_directory", downloads.toString(),
            "download.prompt_for_download", false));
        var browser = new ChromeDriver(service, options);
        try {
            var wait = new WebDriverWait(browser, Duration.ofSeconds(15));
            browser.get("http://127.0.0.1:" + port + "/runs/index.html");
            browser.findElement(By.id("token")).sendKeys("browser-test");
            browser.findElement(By.id("load")).click();
            wait.until(textToBe(By.id("scenario-title"), "Сумма заказа"));
            assertEquals("", browser.findElement(By.id("token")).getDomProperty("value"));
            assertTrue(browser.findElement(By.id("steps")).getText().contains("275 ms"));
            assertEquals(1, browser.findElements(By.cssSelector("#artifacts button")).size());
            assertTrue(browser.findElements(By.cssSelector("#artifacts img")).isEmpty());
            assertTrue(browser.findElement(By.id("diagnose")).isDisplayed());
            assertFitsViewport(browser);
            browser.findElement(By.cssSelector("#artifacts button")).click();
            Path downloaded = downloads.resolve("oneqa-" + file + ".txt");
            wait.until(driver -> Files.isRegularFile(downloaded));
            assertArrayEquals(content, Files.readAllBytes(downloaded));

            browser.manage().window().setSize(new Dimension(390, 844));
            assertFitsViewport(browser);
            var picker = new Select(browser.findElement(By.id("project")));
            picker.selectByIndex(1);
            wait.until(textToBePresentInElementLocated(By.id("runs"), "No runs recorded"));
            assertFalse(browser.findElement(By.id("queue")).isDisplayed());
            assertFalse(browser.findElement(By.id("detail")).isDisplayed());
            picker.selectByIndex(0);
            wait.until(visibilityOfElementLocated(By.id("detail")));
            browser.findElement(By.id("queue")).click();
            wait.until(textToBePresentInElementLocated(By.id("scenarios"), "Waiting for a Vanessa agent"));
            assertEquals(2, runs.list(org, team, project).size());
            browser.findElement(By.id("disconnect")).click();
            assertTrue(browser.findElement(By.id("connect")).isDisplayed());
            assertEquals("", browser.findElement(By.id("steps")).getDomProperty("textContent"));
        } finally {
            browser.quit();
        }
    }

    private static void assertFitsViewport(ChromeDriver browser) {
        assertEquals(Boolean.TRUE, browser.executeScript(
            "return document.documentElement.scrollWidth <= window.innerWidth"));
    }
}
