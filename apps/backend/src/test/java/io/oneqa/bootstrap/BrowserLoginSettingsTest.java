package io.oneqa.bootstrap;

import static org.junit.jupiter.api.Assertions.*;

import io.oneqa.bootstrap.BrowserLoginController.LoginSettings;
import java.util.List;
import org.junit.jupiter.api.Test;

class BrowserLoginSettingsTest {
    @Test
    void disabledByDefaultAndSupportsAnInternalIssuerWithPathPrefix() {
        assertFalse(LoginSettings.from("not-configured", "").enabled());
        var settings = LoginSettings.from("https://sso.example.test/auth/realms/qa", "oneqa-ui");
        assertTrue(settings.enabled());
        assertEquals("https://sso.example.test/auth", settings.url());
        assertEquals("qa", settings.realm());
        assertEquals("oneqa-ui", settings.clientId());
        assertTrue(LoginSettings.from("http://127.0.0.1:8081/realms/test", "browser").enabled());
    }

    @Test
    void rejectsUntrustedBrowserSettingsAtStartup() {
        for (String invalid : List.of("", "http://sso.example/realms/oneqa", "https://sso.example",
                "https://sso.example/realms/", "https://sso.example/realms/demo?url=other",
                "https://sso.example/realms/demo#other", "https://user@sso.example/realms/demo",
                "https://sso.example/realms/demo/other", "https://sso.example/realms/..")) {
            assertThrows(IllegalArgumentException.class, () -> LoginSettings.from(invalid, "oneqa-ui"));
        }
    }
}
