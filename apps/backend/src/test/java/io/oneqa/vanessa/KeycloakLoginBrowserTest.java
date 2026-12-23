package io.oneqa.vanessa;

import static org.junit.jupiter.api.Assertions.*;
import static org.openqa.selenium.support.ui.ExpectedConditions.*;

import io.oneqa.agent.AgentService;
import io.oneqa.bootstrap.OneQaApplication;
import io.oneqa.project.ProjectService;
import io.oneqa.workspace.OrganizationAccessService;
import io.oneqa.workspace.WorkspaceService;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import org.openqa.selenium.By;
import org.openqa.selenium.support.ui.WebDriverWait;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

@SpringBootTest(classes = OneQaApplication.class, webEnvironment = SpringBootTest.WebEnvironment.DEFINED_PORT,
    properties = {
        "server.address=127.0.0.1", "server.port=18087",
        "oneqa.security.issuer=http://127.0.0.1:18181/realms/oneqa-ci",
        "oneqa.security.jwk-set-uri=http://127.0.0.1:18181/realms/oneqa-ci/protocol/openid-connect/certs",
        "oneqa.security.audience=oneqa-api", "oneqa.security.browser-client-id=oneqa-browser"
    })
@EnabledIfEnvironmentVariable(named = "ONEQA_KEYCLOAK_TEST", matches = "true")
class KeycloakLoginBrowserTest {
    @Autowired JdbcTemplate jdbc;
    @Autowired WorkspaceService workspaces;
    @Autowired ProjectService projects;
    @Autowired OrganizationAccessService access;
    @Autowired AgentService agents;
    @TempDir Path temp;

    @Test
    void signsInQueuesRunReadsResultsRefreshesAndEndsRealmSession() throws Exception {
        UUID user = UUID.fromString("cad60125-31a7-42da-9e44-4c20247a574c");
        jdbc.update("INSERT INTO app_users (id, email) VALUES (?, ?)", user, "oneqa-tester@example.test");
        UUID org = workspaces.createOrganization("Interactive " + UUID.randomUUID());
        UUID team = workspaces.createWorkspace(org, "QA");
        UUID project = projects.create(org, team, "ERP", null);
        access.addMember(org, user, OrganizationAccessService.Role.ADMIN);
        var agent = agents.register(org, "windows-demo", List.of("vanessa"));
        String url = "http://127.0.0.1:18087/runs/index.html";
        var browser = BrowserTestSupport.chrome(temp);
        try {
            var wait = new WebDriverWait(browser, Duration.ofSeconds(30));
            // An unsolicited callback must not create an authenticated session.
            browser.get(url + "#state=unsolicited&code=invalid");
            wait.until(elementToBeClickable(By.id("sign-in"))).click();
            wait.until(visibilityOfElementLocated(By.id("username")));
            String redirect = browser.getCurrentUrl();
            assertTrue(redirect.startsWith("http://127.0.0.1:18181/realms/oneqa-ci/"));
            assertTrue(redirect.contains("code_challenge_method=S256"));
            assertTrue(redirect.contains("response_type=code"));
            assertTrue(redirect.contains("nonce="));
            assertTrue(redirect.contains("state="));
            browser.findElement(By.id("username")).sendKeys("oneqa-tester");
            browser.findElement(By.id("password")).sendKeys(System.getenv("ONEQA_TEST_PASSWORD"));
            browser.findElement(By.id("kc-login")).click();
            wait.until(textToBePresentInElementLocated(By.id("runs"), "No runs recorded"));
            assertEquals(url, browser.getCurrentUrl());
            assertFalse(browser.findElement(By.id("token")).isDisplayed());
            assertEquals("ADMIN", browser.findElement(By.id("role")).getText());
            browser.findElement(By.id("queue")).click();
            wait.until(textToBePresentInElementLocated(By.id("scenarios"), "Waiting for a Vanessa agent"));
            BrowserTestSupport.runDemo(18087, project, agent, temp);
            browser.findElement(By.id("refresh")).click();
            wait.until(textToBe(By.id("scenario-title"), "Сумма заказа"));
            assertEquals(2, browser.findElements(By.cssSelector("#artifacts button")).size());
            // The realm's access tokens live for 20 seconds, below the 30-second refresh threshold.
            assertEquals(Boolean.TRUE, browser.executeScript("""
                return performance.getEntriesByType('resource')
                  .filter(r => r.name.endsWith('/protocol/openid-connect/token')).length >= 2
                """));
            assertEquals(Boolean.TRUE, browser.executeScript("""
                return [localStorage, sessionStorage].every(s => Object.values(s)
                  .every(value => !value.includes('eyJ')))
                """));
            var oldPage = browser.findElement(By.tagName("html"));
            browser.findElement(By.id("disconnect")).click();
            wait.until(stalenessOf(oldPage));
            wait.until(elementToBeClickable(By.id("sign-in"))).click();
            wait.until(visibilityOfElementLocated(By.id("username")));
        } finally {
            browser.quit();
        }
    }
}
