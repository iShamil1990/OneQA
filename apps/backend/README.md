# Backend

Run with `./mvnw spring-boot:run`.

### Vanessa execution history

Open `/runs/index.html` on the OneQA backend origin. Enter the organization,
workspace and project UUIDs and an access token issued for the OneQA API.
The page uses the token in memory for same-origin requests. Reloading the page
clears it. The execution history shows runs, scenarios, steps and artifact
references. Organization owners and administrators can request AI diagnosis
of failed scenarios when the [model is configured](../../docs/architecture/ai-direction.md).
