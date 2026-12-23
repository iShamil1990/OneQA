package io.oneqa.bootstrap;

import java.net.URI;
import java.util.Set;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
class BrowserLoginController {
    private final LoginSettings settings;

    BrowserLoginController(@Value("${oneqa.security.issuer:}") String issuer,
                           @Value("${oneqa.security.browser-client-id:}") String clientId) {
        this.settings = LoginSettings.from(issuer, clientId);
    }

    /** Only public metadata. The provider comes from the same trusted issuer as the API. */
    @GetMapping("/api/system/browser-login")
    ResponseEntity<LoginSettings> loginSettings() {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(settings);
    }

    record LoginSettings(boolean enabled, String url, String realm, String clientId) {
        static LoginSettings from(String issuer, String clientId) {
            if (clientId.isBlank()) return new LoginSettings(false, null, null, null);
            URI uri = URI.create(issuer);
            var host = uri.getHost();
            boolean loopback = host != null && Set.of("localhost", "127.0.0.1", "[::1]").contains(host);
            if (host == null || uri.getRawUserInfo() != null || uri.getRawQuery() != null
                    || uri.getRawFragment() != null || !uri.normalize().equals(uri)
                    || !("https".equals(uri.getScheme()) || loopback && "http".equals(uri.getScheme()))) {
                throw new IllegalArgumentException("Browser login needs an HTTPS issuer or a loopback test issuer");
            }
            String marker = "/realms/";
            int index = issuer.lastIndexOf(marker);
            if (index < 0 || !issuer.substring(index + marker.length()).matches("[a-zA-Z0-9._-]+")
                    || !clientId.matches("[a-zA-Z0-9._-]+")) {
                throw new IllegalArgumentException("Expected a Keycloak realm issuer and public client ID");
            }
            return new LoginSettings(true, issuer.substring(0, index),
                issuer.substring(index + marker.length()), clientId);
        }
    }
}
