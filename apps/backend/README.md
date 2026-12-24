# Backend

Run with Java 21, Maven and [PostgreSQL](../../docs/development/database.md).
Use `mvn spring-boot:run` from this directory.

## Vanessa execution history

Open `/runs/index.html` on the OneQA backend origin. Sign in with Keycloak
when configured or enter a user access token issued for the OneQA API.
The page lists projects available to that user,
keeps the token in memory and clears it on disconnect or reload. Each read
and write still checks server-side membership and permissions.

The latest run and its first failure are selected by default. Refresh retains
the selection when possible. Members can inspect steps and download stored
files. Owners and admins can queue runs and request diagnosis when the
[model is configured](../../docs/architecture/ai-direction.md).
See the [Windows demo](../../docs/operations/vanessa-first-run.md).

## Verification

Run `mvn -B --no-transfer-progress verify` with a disposable test database and
Python 3.10+ available as `python3` (`python` on Windows). Override the
executable with `-Doneqa.python=PATH`. The worker test starts the backend
on loopback, runs the Python CLI with a demo launcher and reads the saved data.

The browser test runs when `CHROMEWEBDRIVER` points to the directory containing
ChromeDriver, as on the CI runner. Use a matching installation of Google Chrome.
The test exercises the real API and UI with a test JWT decoder. It covers
project selection, role-specific actions, download contents, narrow and wide
layouts, queueing and disconnect. CI also runs KeycloakLoginBrowserTest with
a disposable realm to exercise PKCE, token refresh, a demo run and logout.
See the [Windows test command](../../docs/operations/vanessa-first-run.md#ci-windows).
