package com.example.contacts.api;

import com.example.contacts.controller.ContactController;
import com.example.contacts.domain.entity.Contact;
import com.example.contacts.domain.value.Email;
import com.example.contacts.domain.value.PhoneNumber;
import com.example.contacts.observer.AuditLogger;
import com.example.contacts.repository.SqliteContactRepository;
import com.example.contacts.service.CommandManager;
import com.example.contacts.service.ContactService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

/**
 * HTTP integration tests: real Javalin server on an ephemeral port against a
 * real SQLite database in a temp dir, driven by {@link HttpClient}.
 */
class ContactApiIntegrationTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    @TempDir
    Path tempDir;

    private SqliteContactRepository repo;
    private ContactController controller;
    private ContactApiServer server;
    private AuditLogger auditLogger;
    private HttpClient http;
    private String baseUrl;

    @BeforeEach
    void setup() {
        repo = new SqliteContactRepository(tempDir.resolve("api-test.db").toString());
        auditLogger = new AuditLogger(tempDir.resolve("audit.log"), false);
        CommandManager commandManager = new CommandManager();
        commandManager.setLogger(auditLogger);
        controller = new ContactController(new ContactService(repo, commandManager));
        server = new ContactApiServer(controller, repo, auditLogger, 0);
        server.start();
        http = HttpClient.newHttpClient();
        baseUrl = "http://127.0.0.1:" + server.port() + "/api/v1";
    }

    @AfterEach
    void tearDown() {
        if (server != null) server.stop();
        if (repo != null) repo.close();
    }

    private HttpResponse<String> send(String method, String path, String body, String... headers) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(baseUrl + path))
                .timeout(Duration.ofSeconds(10));
        for (int i = 0; i + 1 < headers.length; i += 2) {
            builder.header(headers[i], headers[i + 1]);
        }
        if (body != null) {
            builder.header("Content-Type", "application/json");
            builder.method(method, HttpRequest.BodyPublishers.ofString(body));
        } else {
            builder.method(method, HttpRequest.BodyPublishers.noBody());
        }
        return http.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }

    private JsonNode json(String body) throws Exception {
        return MAPPER.readTree(body);
    }

    private String header(HttpResponse<?> response, String name) {
        return response.headers().firstValue(name).orElse("");
    }

    private void assertProblem(HttpResponse<String> response, int expectedStatus) throws Exception {
        assertEquals(expectedStatus, response.statusCode());
        assertTrue(header(response, "Content-Type").contains("application/problem+json"),
                "expected problem+json, got: " + header(response, "Content-Type"));
        JsonNode problem = json(response.body());
        assertTrue(problem.hasNonNull("type"), response.body());
        assertTrue(problem.hasNonNull("title"), response.body());
        assertEquals(expectedStatus, problem.get("status").asInt(), response.body());
        assertTrue(problem.hasNonNull("detail"), response.body());
        assertTrue(problem.hasNonNull("instance"), response.body());
    }

    @Test
    void healthEndpointReturnsUp() throws Exception {
        HttpResponse<String> response = send("GET", "/health", null);
        assertEquals(200, response.statusCode());
        JsonNode body = json(response.body());
        assertEquals("UP", body.get("status").asText());
        assertEquals("1.0-SNAPSHOT", body.get("version").asText());
    }

    @Test
    void fullCrudLifecycleWithOptimisticLocking() throws Exception {
        String createBody = """
                {"firstName":"Ivan","lastName":"Petrenko",
                 "phones":["+380671234567"],"emails":["ivan@test.com"],
                 "address":{"street":"Khreshchatyk","city":"Kyiv","region":"Kyiv","postalCode":"01001","country":"Ukraine"}}
                """;
        HttpResponse<String> created = send("POST", "/contacts", createBody);
        assertEquals(201, created.statusCode(), created.body());
        String id = json(created.body()).get("id").asText();
        String etag1 = header(created, "ETag");
        assertFalse(etag1.isBlank());
        assertTrue(header(created, "Location").endsWith("/api/v1/contacts/" + id));

        HttpResponse<String> fetched = send("GET", "/contacts/" + id, null);
        assertEquals(200, fetched.statusCode());
        assertEquals(etag1, header(fetched, "ETag"));
        assertEquals(etag1.trim().replace("\"", ""), json(fetched.body()).get("etag").asText());

        String updateBody = """
                {"firstName":"Ivan","lastName":"Petrenko-Updated",
                 "phones":["+380671234567"],"emails":["ivan@test.com"]}
                """;
        // Missing If-Match -> 428
        assertProblem(send("PUT", "/contacts/" + id, updateBody), 428);
        // Stale If-Match -> 412, detail carries the current ETag
        HttpResponse<String> stale = send("PUT", "/contacts/" + id, updateBody, "If-Match", "\"stale-etag\"");
        assertProblem(stale, 412);
        assertTrue(json(stale.body()).get("detail").asText().contains(etag1),
                "412 detail must include current ETag: " + stale.body());
        // Valid If-Match -> 200 with rotated ETag
        HttpResponse<String> updated = send("PUT", "/contacts/" + id, updateBody, "If-Match", etag1);
        assertEquals(200, updated.statusCode(), updated.body());
        assertEquals("Petrenko-Updated", json(updated.body()).get("lastName").asText());
        String etag2 = header(updated, "ETag");
        assertFalse(etag2.isBlank());
        assertNotEquals(etag1, etag2);

        HttpResponse<String> archived = send("POST", "/contacts/" + id + "/archive", null);
        assertEquals(200, archived.statusCode(), archived.body());
        assertEquals("ARCHIVED", json(archived.body()).get("status").asText());
        assertFalse(header(archived, "ETag").isBlank());

        HttpResponse<String> restored = send("POST", "/contacts/" + id + "/restore", null);
        assertEquals(200, restored.statusCode(), restored.body());
        assertEquals("ACTIVE", json(restored.body()).get("status").asText());

        assertEquals(204, send("DELETE", "/contacts/" + id, null).statusCode());
        assertProblem(send("GET", "/contacts/" + id, null), 404);
    }

    @Test
    void validationErrorReturns422ProblemDetail() throws Exception {
        String body = """
                {"firstName":"Ivan","lastName":"Petrenko","phones":["123"],"emails":[]}
                """;
        HttpResponse<String> response = send("POST", "/contacts", body);
        assertProblem(response, 422);
        JsonNode violations = json(response.body()).get("violations");
        assertNotNull(violations);
        assertEquals("phone", violations.get(0).get("field").asText());
        assertTrue(repo.findAll().isEmpty());
    }

    @Test
    void missingContactReturns404ProblemDetail() throws Exception {
        HttpResponse<String> response = send("GET", "/contacts/" + UUID.randomUUID(), null);
        assertProblem(response, 404);
        assertTrue(json(response.body()).get("detail").asText().contains("not found"));
    }

    @Test
    void malformedJsonReturns400ProblemDetail() throws Exception {
        HttpResponse<String> response = send("POST", "/contacts", "{not-json");
        assertProblem(response, 400);
    }

    @Test
    void idempotencyKeyReplayDoesNotCreateSecondContact() throws Exception {
        String body = """
                {"firstName":"Ivan","lastName":"Petrenko",
                 "phones":["+380671234567"],"emails":["ivan@test.com"]}
                """;
        HttpResponse<String> first = send("POST", "/contacts", body, "Idempotency-Key", "key-1");
        assertEquals(201, first.statusCode(), first.body());
        String id1 = json(first.body()).get("id").asText();

        HttpResponse<String> replay = send("POST", "/contacts", body, "Idempotency-Key", "key-1");
        assertEquals(201, replay.statusCode(), replay.body());
        assertEquals(id1, json(replay.body()).get("id").asText(), "replay must return the stored response");
        assertEquals(1, repo.findAll().size(), "replay must not create a second contact");
    }

    @Test
    void idempotencyKeyReuseWithDifferentBodyReturns409() throws Exception {
        String bodyA = """
                {"firstName":"Ivan","lastName":"Petrenko",
                 "phones":["+380671234567"],"emails":["ivan@test.com"]}
                """;
        String bodyB = """
                {"firstName":"Petro","lastName":"Petrenko",
                 "phones":["+380671234567"],"emails":["ivan@test.com"]}
                """;
        assertEquals(201, send("POST", "/contacts", bodyA, "Idempotency-Key", "key-2").statusCode());

        HttpResponse<String> conflict = send("POST", "/contacts", bodyB, "Idempotency-Key", "key-2");
        assertProblem(conflict, 409);
        assertEquals(1, repo.findAll().size());
    }

    @Test
    void listSupportsFilteringAndSorting() throws Exception {
        repo.save(Contact.createNew("Zoe", "Alpha", List.of(new PhoneNumber("0671111111")), List.of(), null));
        repo.save(Contact.createNew("Aaron", "Zulu", List.of(new PhoneNumber("0672222222")), List.of(), null));
        Contact mia = Contact.createNew("Mia", "Beta", List.of(new PhoneNumber("0673333333")), List.of(), null);
        mia.archive();
        repo.save(mia);

        JsonNode sorted = json(send("GET", "/contacts?sortBy=lastName", null).body());
        assertEquals(3, sorted.size());
        assertEquals("Alpha", sorted.get(0).get("lastName").asText());
        assertEquals("Beta", sorted.get(1).get("lastName").asText());
        assertEquals("Zulu", sorted.get(2).get("lastName").asText());

        JsonNode archivedOnly = json(send("GET", "/contacts?status=ARCHIVED", null).body());
        assertEquals(1, archivedOnly.size());
        assertEquals("Mia", archivedOnly.get(0).get("firstName").asText());

        JsonNode searched = json(send("GET", "/contacts?q=Zoe", null).body());
        assertEquals(1, searched.size());
        assertEquals("Alpha", searched.get(0).get("lastName").asText());

        String today = LocalDate.now().toString();
        JsonNode ranged = json(send("GET", "/contacts?from=" + today + "&to=" + today, null).body());
        assertEquals(3, ranged.size());

        assertProblem(send("GET", "/contacts?sortBy=bogus", null), 400);
    }

    @Test
    void batchDeleteEndpointDeletesAndIsUndoableViaController() throws Exception {
        Contact c1 = Contact.createNew("One", "First", List.of(new PhoneNumber("0671111111")), List.of(), null);
        Contact c2 = Contact.createNew("Two", "Second", List.of(new PhoneNumber("0672222222")), List.of(), null);
        Contact c3 = Contact.createNew("Three", "Third", List.of(new PhoneNumber("0673333333")), List.of(), null);
        repo.save(c1);
        repo.save(c2);
        repo.save(c3);

        String body = "{\"ids\":[\"" + c1.getId() + "\",\"" + c2.getId() + "\"]}";
        HttpResponse<String> response = send("POST", "/contacts/batch-delete", body);
        assertEquals(200, response.statusCode(), response.body());
        JsonNode result = json(response.body());
        assertEquals(2, result.get("count").asInt());
        assertEquals(2, result.get("ids").size());
        assertEquals(1, repo.findAll().size());

        // Unified under CommandManager: a single undo restores the whole batch.
        controller.undo();
        assertEquals(3, repo.findAll().size());
    }

    @Test
    void getContactWithAsOfReturnsHistoricalSnapshot() throws Exception {
        String createBody = """
                {"firstName":"Ivan","lastName":"Petrenko",
                 "phones":["+380671234567"],"emails":["ivan@test.com"]}
                """;
        HttpResponse<String> created = send("POST", "/contacts", createBody);
        assertEquals(201, created.statusCode(), created.body());
        String id = json(created.body()).get("id").asText();
        String etag = header(created, "ETag");

        Thread.sleep(10);
        LocalDateTime between = LocalDateTime.now();
        Thread.sleep(10);

        String updateBody = """
                {"firstName":"Ivan","lastName":"Kovalenko",
                 "phones":["+380671234567"],"emails":["ivan@test.com"]}
                """;
        assertEquals(200, send("PUT", "/contacts/" + id, updateBody, "If-Match", etag).statusCode());

        HttpResponse<String> snapshot = send("GET", "/contacts/" + id + "?asOf=" + between, null);
        assertEquals(200, snapshot.statusCode(), snapshot.body());
        assertEquals("Petrenko", json(snapshot.body()).get("lastName").asText());

        HttpResponse<String> current = send("GET", "/contacts/" + id, null);
        assertEquals("Kovalenko", json(current.body()).get("lastName").asText());

        // Before the contact existed -> 404; malformed asOf -> 400.
        assertProblem(send("GET", "/contacts/" + id + "?asOf=2000-01-01T00:00:00", null), 404);
        assertProblem(send("GET", "/contacts/" + id + "?asOf=not-a-date", null), 400);
    }

    @Test
    void commandStatusUndoRedoOverHttp() throws Exception {
        JsonNode initial = json(send("GET", "/commands/status", null).body());
        assertFalse(initial.get("canUndo").asBoolean());
        assertFalse(initial.get("canRedo").asBoolean());
        assertEquals(0, initial.get("undoStackSize").asInt());

        HttpResponse<String> nothingToUndo = send("POST", "/commands/undo", null);
        assertProblem(nothingToUndo, 409);
        assertTrue(json(nothingToUndo.body()).get("detail").asText().contains("Nothing to undo"));

        String createBody = """
                {"firstName":"Ivan","lastName":"Petrenko",
                 "phones":["+380671234567"],"emails":["ivan@test.com"]}
                """;
        HttpResponse<String> created = send("POST", "/contacts", createBody);
        assertEquals(201, created.statusCode(), created.body());
        String id = json(created.body()).get("id").asText();

        JsonNode afterCreate = json(send("GET", "/commands/status", null).body());
        assertTrue(afterCreate.get("canUndo").asBoolean());
        assertEquals(1, afterCreate.get("undoStackSize").asInt());

        HttpResponse<String> undone = send("POST", "/commands/undo", null);
        assertEquals(200, undone.statusCode(), undone.body());
        assertFalse(json(undone.body()).get("canUndo").asBoolean());
        assertTrue(json(undone.body()).get("canRedo").asBoolean());
        assertProblem(send("GET", "/contacts/" + id, null), 404);

        HttpResponse<String> redone = send("POST", "/commands/redo", null);
        assertEquals(200, redone.statusCode(), redone.body());
        assertTrue(json(redone.body()).get("canUndo").asBoolean());
        assertEquals(200, send("GET", "/contacts/" + id, null).statusCode());

        HttpResponse<String> nothingToRedo = send("POST", "/commands/redo", null);
        assertProblem(nothingToRedo, 409);
        assertTrue(json(nothingToRedo.body()).get("detail").asText().contains("Nothing to redo"));
    }

    @Test
    void dryRunImportDoesNotPersistAndCommitDoes() throws Exception {
        repo.save(Contact.createNew("Existing", "Person",
                List.of(new PhoneNumber("+380672222222")),
                List.of(new Email("clone@test.com")), null));

        String csv = String.join("\n",
                "firstName,lastName,phones,emails,address",
                "New,Person,+380671111111,new@test.com,",
                "New,Person,+380671111111,new@test.com,",
                "Existing,Clone,+380672222222,clone@test.com,");

        HttpResponse<String> dryRun = send("POST", "/contacts/import?dryRun=true", csv);
        assertEquals(200, dryRun.statusCode(), dryRun.body());
        JsonNode preview = json(dryRun.body());
        assertTrue(preview.get("dryRun").asBoolean());
        assertEquals(1, preview.get("acceptedCount").asInt());
        assertEquals(1, preview.get("withinFileDuplicates").asInt());
        assertEquals(1, preview.get("againstExistingDuplicates").asInt());
        assertEquals(2, preview.get("duplicateCount").asInt());
        assertEquals("New", preview.get("acceptedPreview").get(0).get("firstName").asText());
        assertEquals(1, repo.findAll().size(), "dry-run must not persist anything");

        HttpResponse<String> committed = send("POST", "/contacts/import?dryRun=false", csv);
        assertEquals(201, committed.statusCode(), committed.body());
        JsonNode result = json(committed.body());
        assertFalse(result.get("dryRun").asBoolean());
        assertEquals(1, result.get("acceptedCount").asInt());
        assertEquals(2, repo.findAll().size(), "committed import persists accepted rows");

        // Empty body -> 400 problem detail.
        assertProblem(send("POST", "/contacts/import?dryRun=true", ""), 400);
    }

    @Test
    void auditStreamDeliversEventsToConnectedClient() throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create(baseUrl + "/audit/stream"))
                .header("Accept", "text/event-stream")
                .timeout(Duration.ofSeconds(10))
                .GET()
                .build();
        CompletableFuture<HttpResponse<Stream<String>>> future =
                http.sendAsync(request, HttpResponse.BodyHandlers.ofLines());

        BlockingQueue<String> lines = new LinkedBlockingQueue<>();
        AtomicReference<HttpResponse<Stream<String>>> responseRef = new AtomicReference<>();
        Thread reader = new Thread(() -> {
            try {
                HttpResponse<Stream<String>> response = future.join();
                responseRef.set(response);
                response.body().forEach(lines::offer);
            } catch (Exception ignored) {
                // Stream closed during test cleanup.
            }
        });
        reader.setDaemon(true);
        reader.start();

        try {
            Thread.sleep(500); // allow listener registration
            String createBody = """
                    {"firstName":"Stream","lastName":"Watcher",
                     "phones":["+380674445555"],"emails":["stream@test.com"]}
                    """;
            assertEquals(201, send("POST", "/contacts", createBody).statusCode());

            String found = null;
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            while (found == null && System.nanoTime() < deadline) {
                String line = lines.poll(200, TimeUnit.MILLISECONDS);
                if (line != null && line.contains("CreateContactCommand")) {
                    found = line;
                }
            }
            assertNotNull(found, "expected an audit SSE event for CreateContactCommand");
            assertTrue(found.contains("\"action\":\"EXECUTE\""), found);
        } finally {
            HttpResponse<Stream<String>> response = responseRef.get();
            if (response != null) {
                response.body().close();
            }
            future.cancel(true);
        }
    }

    @Test
    void openApiSpecIsValidAndDocumentsEndpoints() throws Exception {
        HttpResponse<String> response = send("GET", "/openapi.json", null);
        assertEquals(200, response.statusCode());
        assertTrue(header(response, "Content-Type").contains("application/json"));

        JsonNode spec = json(response.body());
        assertEquals("3.1.0", spec.get("openapi").asText());
        JsonNode paths = spec.get("paths");
        assertTrue(paths.has("/contacts/{id}"), response.body());
        assertTrue(paths.has("/contacts/import"), response.body());
        assertTrue(paths.has("/contacts/batch-delete"), response.body());
        assertTrue(paths.has("/commands/status"), response.body());
        assertTrue(paths.has("/commands/undo"), response.body());
        assertTrue(paths.has("/commands/redo"), response.body());
        assertTrue(paths.has("/audit/stream"), response.body());
        assertTrue(spec.get("components").get("schemas").has("ProblemDetail"), response.body());

        String raw = response.body();
        assertTrue(raw.contains("asOf"), raw);
        assertTrue(raw.contains("dryRun"), raw);
        assertTrue(raw.contains("ETag"), raw);
        assertTrue(raw.contains("If-Match"), raw);
        assertTrue(raw.contains("Idempotency-Key"), raw);
        assertTrue(raw.contains("application/problem+json"), raw);
    }

    private HttpResponse<String> sendAbsolute(String path) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(
                        URI.create("http://127.0.0.1:" + server.port() + path))
                .timeout(Duration.ofSeconds(10))
                .GET()
                .build();
        return http.send(request, HttpResponse.BodyHandlers.ofString());
    }

    @Test
    void dashboardRootServesIndexHtml() throws Exception {
        HttpResponse<String> response = sendAbsolute("/");
        assertEquals(200, response.statusCode());
        assertTrue(header(response, "Content-Type").contains("text/html"),
                "expected text/html, got: " + header(response, "Content-Type"));
        assertTrue(response.body().contains("Contact Manager Pro"), "dashboard title present");
        assertTrue(response.body().contains("/api/v1/audit/stream"),
                "dashboard wires the SSE audit stream");
    }

    @Test
    void docsServesSwaggerUiAndSwaggerUiAliasRedirects() throws Exception {
        HttpResponse<String> response = sendAbsolute("/docs");
        assertEquals(200, response.statusCode());
        assertTrue(header(response, "Content-Type").contains("text/html"),
                "expected text/html, got: " + header(response, "Content-Type"));
        assertTrue(response.body().contains("/api/v1/openapi.json"),
                "Swagger UI must point at the OpenAPI document");
        assertTrue(response.body().contains("SwaggerUIBundle"), "Swagger UI bundle initialized");

        HttpResponse<String> alias = sendAbsolute("/swagger-ui");
        assertEquals(302, alias.statusCode());
        assertTrue(header(alias, "Location").endsWith("/docs"),
                "expected redirect to /docs, got: " + header(alias, "Location"));
    }
}
