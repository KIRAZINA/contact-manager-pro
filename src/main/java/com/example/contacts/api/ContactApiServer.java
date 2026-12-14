package com.example.contacts.api;

import com.example.contacts.api.dto.AddressDto;
import com.example.contacts.api.dto.BatchDeleteRequest;
import com.example.contacts.api.dto.BatchDeleteResponse;
import com.example.contacts.api.dto.CommandStackStatus;
import com.example.contacts.api.dto.ContactEtag;
import com.example.contacts.api.dto.ContactRequest;
import com.example.contacts.api.dto.ContactResponse;
import com.example.contacts.api.dto.ImportResultResponse;
import com.example.contacts.command.ImportReport;
import com.example.contacts.controller.ContactController;
import com.example.contacts.domain.entity.Contact;
import com.example.contacts.domain.enum_.ContactStatus;
import com.example.contacts.domain.factory.ContactFactory;
import com.example.contacts.domain.value.Address;
import com.example.contacts.domain.value.Email;
import com.example.contacts.domain.value.PhoneNumber;
import com.example.contacts.exception.ExportException;
import com.example.contacts.exception.ImportException;
import com.example.contacts.exception.ValidationException;
import com.example.contacts.observer.AuditEvent;
import com.example.contacts.observer.AuditListener;
import com.example.contacts.observer.AuditLogger;
import com.example.contacts.repository.IdempotencyRepository;
import io.javalin.Javalin;
import io.javalin.http.Context;
import io.javalin.http.sse.SseHandler;
import io.javalin.http.staticfiles.Location;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;

/**
 * Lightweight Javalin HTTP adapter over {@link ContactController}.
 * All domain operations (validation, commands, undo/redo, auditing) are
 * delegated — this class only translates HTTP &lt;-&gt; DTOs and maps errors
 * to RFC 9457 Problem Details. Idempotent POSTs are replayed from the
 * SQLite-backed {@link IdempotencyRepository} without re-executing.
 */
public final class ContactApiServer {

    private final ContactController controller;
    private final IdempotencyRepository idempotencyRepository;
    private final AuditLogger auditLogger;
    private final int configuredPort;
    private final ObjectMapper mapper;
    /** Serializes check-execute-store for keyed POSTs so concurrent retries cannot double-create. */
    private final Object idempotencyLock = new Object();
    private final String indexHtml;
    private final String swaggerHtml;
    private Javalin app;

    public ContactApiServer(ContactController controller,
                            IdempotencyRepository idempotencyRepository,
                            AuditLogger auditLogger,
                            int port) {
        this.controller = controller;
        this.idempotencyRepository = idempotencyRepository;
        this.auditLogger = auditLogger;
        this.configuredPort = port;
        this.indexHtml = loadClasspathResource("/public/index.html");
        this.swaggerHtml = loadClasspathResource("/public/swagger.html");
        this.mapper = new ObjectMapper()
                .registerModule(new JavaTimeModule())
                .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS)
                .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);
    }

    public synchronized void start() {
        if (app != null) return;
        app = Javalin.create(config -> config.staticFiles.add("/public", Location.CLASSPATH));
        registerExceptionHandlers();
        // Embedded web dashboard + Swagger UI (classpath /public assets).
        app.get("/", ctx -> ctx.html(indexHtml));
        app.get("/docs", ctx -> ctx.html(swaggerHtml));
        app.get("/swagger-ui", ctx -> ctx.redirect("/docs"));
        // Batch-delete/import registered before /{id} routes so literal segments win.
        app.post("/api/v1/contacts/batch-delete", this::handleBatchDelete);
        app.post("/api/v1/contacts/import", this::handleImport);
        app.get("/api/v1/health", this::handleHealth);
        app.get("/api/v1/openapi.json", this::handleOpenApi);
        app.get("/api/v1/audit/stream", new SseHandler(client -> {
            if (auditLogger == null) {
                client.close();
                return;
            }
            CountDownLatch done = new CountDownLatch(1);
            AuditListener listener = event -> {
                try {
                    client.sendEvent("audit", jsonOf(event));
                } catch (Exception ignored) {
                    // Client disconnected mid-dispatch; unregistered by onClose.
                }
            };
            auditLogger.addListener(listener);
            client.onClose(() -> {
                auditLogger.removeListener(listener);
                done.countDown();
            });
            try {
                done.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                auditLogger.removeListener(listener);
            }
        }));
        app.get("/api/v1/commands/status", this::handleCommandStatus);
        app.post("/api/v1/commands/undo", this::handleUndo);
        app.post("/api/v1/commands/redo", this::handleRedo);
        app.get("/api/v1/contacts", this::handleListContacts);
        app.get("/api/v1/contacts/{id}", this::handleGetContact);
        app.post("/api/v1/contacts", this::handleCreateContact);
        app.put("/api/v1/contacts/{id}", this::handleUpdateContact);
        app.post("/api/v1/contacts/{id}/archive", this::handleArchive);
        app.post("/api/v1/contacts/{id}/restore", this::handleRestore);
        app.delete("/api/v1/contacts/{id}", this::handleDelete);
        app.start(configuredPort);
    }

    public synchronized void stop() {
        if (app != null) {
            app.stop();
            app = null;
        }
    }

    /** Actual bound port after {@link #start()} (meaningful for ephemeral port 0). */
    public int port() {
        return (app != null) ? app.port() : configuredPort;
    }

    // ---------- Exception mapping (RFC 9457) ----------

    private void registerExceptionHandlers() {
        app.exception(ValidationException.class, (e, ctx) -> writeProblem(ctx,
                ProblemDetail.withViolations(422, "Unprocessable Entity", e.getMessage(), ctx.path(),
                        List.of(new ProblemDetail.Violation(
                                e.field() != null ? e.field() : "request", e.getMessage())))));
        app.exception(NoSuchElementException.class, (e, ctx) -> writeProblem(ctx,
                ProblemDetail.of(404, "Not Found", e.getMessage(), ctx.path())));
        app.exception(PreconditionFailedException.class, (e, ctx) -> {
            if (e.currentEtag() != null) {
                ctx.header("ETag", e.currentEtag());
            }
            writeProblem(ctx, ProblemDetail.of(412, "Precondition Failed", e.getMessage(), ctx.path()));
        });
        app.exception(IdempotencyConflictException.class, (e, ctx) -> writeProblem(ctx,
                ProblemDetail.of(409, "Conflict", e.getMessage(), ctx.path())));
        app.exception(ImportException.class, (e, ctx) -> writeProblem(ctx,
                ProblemDetail.of(400, "Bad Request", e.getMessage(), ctx.path())));
        app.exception(ExportException.class, (e, ctx) -> writeProblem(ctx,
                ProblemDetail.of(409, "Conflict", e.getMessage(), ctx.path())));
        app.exception(DateTimeParseException.class, (e, ctx) -> writeProblem(ctx,
                ProblemDetail.of(400, "Bad Request",
                        "Invalid date format (expected YYYY-MM-DD): " + e.getParsedString(), ctx.path())));
        app.exception(IllegalArgumentException.class, (e, ctx) -> writeProblem(ctx,
                ProblemDetail.of(400, "Bad Request", e.getMessage(), ctx.path())));
        app.exception(Exception.class, (e, ctx) -> writeProblem(ctx,
                ProblemDetail.of(500, "Internal Server Error", e.getMessage(), ctx.path())));
    }

    // ---------- Handlers ----------

    private void handleHealth(Context ctx) {
        Map<String, String> body = new LinkedHashMap<>();
        body.put("status", "UP");
        body.put("version", "1.0-SNAPSHOT");
        writeJson(ctx, 200, jsonOf(body));
    }

    private void handleListContacts(Context ctx) {
        List<Contact> result = controller.listContacts();

        String q = ctx.queryParam("q");
        if (q != null && !q.isBlank()) {
            Set<UUID> ids = new HashSet<>();
            controller.search(q).forEach(c -> ids.add(c.getId()));
            result = result.stream().filter(c -> ids.contains(c.getId())).toList();
        }

        String statusRaw = ctx.queryParam("status");
        if (statusRaw != null && !statusRaw.isBlank()) {
            ContactStatus status = ContactStatus.valueOf(statusRaw.trim().toUpperCase(Locale.ROOT));
            Set<UUID> ids = new HashSet<>();
            controller.filterByStatus(status).forEach(c -> ids.add(c.getId()));
            result = result.stream().filter(c -> ids.contains(c.getId())).toList();
        }

        String fromRaw = ctx.queryParam("from");
        String toRaw = ctx.queryParam("to");
        if ((fromRaw != null && !fromRaw.isBlank()) || (toRaw != null && !toRaw.isBlank())) {
            LocalDate from = (fromRaw == null || fromRaw.isBlank()) ? null : LocalDate.parse(fromRaw.trim());
            LocalDate to = (toRaw == null || toRaw.isBlank()) ? null : LocalDate.parse(toRaw.trim());
            Set<UUID> ids = new HashSet<>();
            controller.filterByCreatedDate(from, to).forEach(c -> ids.add(c.getId()));
            result = result.stream().filter(c -> ids.contains(c.getId())).toList();
        }

        String sortBy = ctx.queryParam("sortBy");
        if (sortBy != null && !sortBy.isBlank()) {
            Comparator<Contact> comparator = switch (sortBy.trim()) {
                case "firstName" -> Comparator.comparing(Contact::getFirstName);
                case "lastName" -> Comparator.comparing(Contact::getLastName);
                case "createdAt" -> Comparator.comparing(Contact::getCreatedAt);
                default -> throw new IllegalArgumentException(
                        "Invalid sortBy value: " + sortBy + " (expected firstName, lastName, or createdAt)");
            };
            result = result.stream().sorted(comparator).toList();
        }

        List<ContactResponse> dtos = result.stream().map(ContactResponse::from).toList();
        writeJson(ctx, 200, jsonOf(dtos));
    }

    private void handleGetContact(Context ctx) {
        UUID id = parseId(ctx);
        String asOfRaw = ctx.queryParam("asOf");
        if (asOfRaw != null && !asOfRaw.isBlank()) {
            LocalDateTime asOf;
            try {
                asOf = LocalDateTime.parse(asOfRaw.trim());
            } catch (DateTimeParseException e) {
                throw new IllegalArgumentException(
                        "Invalid asOf format (expected ISO-8601 LocalDateTime): " + asOfRaw, e);
            }
            Contact snapshot = controller.findContactAsOf(id, asOf)
                    .orElseThrow(() -> new NoSuchElementException(
                            "Contact not found at " + asOf + ": " + id));
            writeJson(ctx, 200, jsonOf(ContactResponse.from(snapshot)), ContactEtag.headerValue(snapshot));
            return;
        }
        Contact contact = requireContact(id);
        writeJson(ctx, 200, jsonOf(ContactResponse.from(contact)), ContactEtag.headerValue(contact));
    }

    private void handleCreateContact(Context ctx) {
        String rawBody = ctx.body();
        String idemKey = ctx.header("Idempotency-Key");
        if (idemKey != null && !idemKey.isBlank()) {
            synchronized (idempotencyLock) {
                doCreate(ctx, rawBody, idemKey);
            }
        } else {
            doCreate(ctx, rawBody, null);
        }
    }

    private void doCreate(Context ctx, String rawBody, String idemKey) {
        if (idemKey != null) {
            var existing = idempotencyRepository.findIdempotencyRecord(idemKey);
            if (existing.isPresent()) {
                var record = existing.get();
                if (!ContactEtag.sha256Hex(rawBody).equals(record.requestHash())) {
                    throw new IdempotencyConflictException(
                            "Idempotency-Key '" + idemKey + "' was already used with a different request payload");
                }
                ctx.status(record.statusCode());
                ctx.contentType("application/json");
                ctx.result(record.responseBody());
                return;
            }
        }

        ContactRequest request = parseBody(ctx, rawBody, ContactRequest.class);
        Contact contact = ContactFactory.create(
                request.firstName(), request.lastName(),
                toPhones(request.phones()), toEmails(request.emails()),
                toAddress(request.address()));
        controller.createContact(contact);

        String body = jsonOf(ContactResponse.from(contact));
        ctx.status(201);
        ctx.header("Location", "/api/v1/contacts/" + contact.getId());
        ctx.header("ETag", ContactEtag.headerValue(contact));
        ctx.contentType("application/json");
        ctx.result(body);

        if (idemKey != null) {
            idempotencyRepository.saveIdempotencyRecord(new IdempotencyRepository.IdempotencyRecord(
                    idemKey,
                    ContactEtag.sha256Hex(rawBody),
                    201,
                    body,
                    LocalDateTime.now().toString()));
        }
    }

    private void handleUpdateContact(Context ctx) {
        String ifMatch = ctx.header("If-Match");
        if (ifMatch == null || ifMatch.isBlank()) {
            writeProblem(ctx, ProblemDetail.of(428, "Precondition Required",
                    "If-Match header is required for updates", ctx.path()));
            return;
        }
        UUID id = parseId(ctx);
        Contact current = requireContact(id);
        String currentEtag = ContactEtag.compute(current);
        if (!currentEtag.equals(ContactEtag.stripQuotes(ifMatch))) {
            String quoted = "\"" + currentEtag + "\"";
            throw new PreconditionFailedException(
                    "If-Match precondition failed: resource was modified, current ETag is " + quoted, quoted);
        }

        ContactRequest request = parseBody(ctx, ctx.body(), ContactRequest.class);
        Contact updated = new Contact(
                current.getId(),
                request.firstName(),
                request.lastName(),
                toPhones(request.phones()),
                toEmails(request.emails()),
                toAddress(request.address()),
                current.getCreatedAt(),
                LocalDateTime.now(),
                current.getStatus());
        controller.updateContact(updated);
        writeJson(ctx, 200, jsonOf(ContactResponse.from(updated)), ContactEtag.headerValue(updated));
    }

    private void handleArchive(Context ctx) {
        UUID id = parseId(ctx);
        Contact contact = requireContact(id);
        controller.archiveContact(contact);
        Contact after = requireContact(id);
        writeJson(ctx, 200, jsonOf(ContactResponse.from(after)), ContactEtag.headerValue(after));
    }

    private void handleRestore(Context ctx) {
        UUID id = parseId(ctx);
        Contact contact = requireContact(id);
        controller.restoreContact(contact);
        Contact after = requireContact(id);
        writeJson(ctx, 200, jsonOf(ContactResponse.from(after)), ContactEtag.headerValue(after));
    }

    private void handleDelete(Context ctx) {
        UUID id = parseId(ctx);
        Contact contact = requireContact(id);
        controller.deleteContact(contact);
        ctx.status(204);
        ctx.result("");
    }

    private void handleBatchDelete(Context ctx) {
        BatchDeleteRequest request = parseBody(ctx, ctx.body(), BatchDeleteRequest.class);
        List<UUID> ids = (request.ids() == null) ? List.of() : request.ids();
        List<UUID> deleted = controller.deleteContacts(ids);
        writeJson(ctx, 200, jsonOf(new BatchDeleteResponse(deleted, deleted.size())));
    }

    private void handleImport(Context ctx) {
        boolean dryRun = Boolean.parseBoolean(ctx.queryParam("dryRun"));
        List<String> lines = new ArrayList<>();
        try (BufferedReader reader = new BufferedReader(new StringReader(ctx.body()))) {
            String line;
            while ((line = reader.readLine()) != null) {
                lines.add(line);
            }
        } catch (IOException e) {
            throw new IllegalArgumentException("Failed to read import body: " + e.getMessage(), e);
        }
        ImportReport report = dryRun ? controller.previewImport(lines) : controller.importLines(lines);
        writeJson(ctx, dryRun ? 200 : 201, jsonOf(ImportResultResponse.from(report, dryRun)));
    }

    private CommandStackStatus commandStatus() {
        return new CommandStackStatus(controller.canUndo(), controller.canRedo(),
                controller.getUndoStackSize(), controller.getRedoStackSize());
    }

    private void handleCommandStatus(Context ctx) {
        writeJson(ctx, 200, jsonOf(commandStatus()));
    }

    private void handleUndo(Context ctx) {
        if (!controller.canUndo()) {
            writeProblem(ctx, ProblemDetail.of(409, "Conflict", "Nothing to undo", ctx.path()));
            return;
        }
        controller.undo();
        writeJson(ctx, 200, jsonOf(commandStatus()));
    }

    private void handleRedo(Context ctx) {
        if (!controller.canRedo()) {
            writeProblem(ctx, ProblemDetail.of(409, "Conflict", "Nothing to redo", ctx.path()));
            return;
        }
        controller.redo();
        writeJson(ctx, 200, jsonOf(commandStatus()));
    }

    private void handleOpenApi(Context ctx) {
        ctx.status(200);
        ctx.contentType("application/json");
        ctx.result(OpenApiSpec.JSON);
    }

    // ---------- Helpers ----------

    private static String loadClasspathResource(String path) {
        try (InputStream in = ContactApiServer.class.getResourceAsStream(path)) {
            if (in == null) {
                throw new IllegalStateException("Missing classpath resource: " + path);
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new IllegalStateException("Failed to load classpath resource: " + path, e);
        }
    }

    private UUID parseId(Context ctx) {
        return UUID.fromString(ctx.pathParam("id"));
    }

    private Contact requireContact(UUID id) {
        return controller.getContact(id)
                .orElseThrow(() -> new NoSuchElementException("Contact not found: " + id));
    }

    private List<PhoneNumber> toPhones(List<String> phones) {
        if (phones == null) return List.of();
        return phones.stream().filter(p -> p != null && !p.isBlank()).map(PhoneNumber::new).toList();
    }

    private List<Email> toEmails(List<String> emails) {
        if (emails == null) return List.of();
        return emails.stream().filter(e -> e != null && !e.isBlank()).map(Email::new).toList();
    }

    private Address toAddress(AddressDto dto) {
        return (dto == null) ? null : dto.toDomain();
    }

    private <T> T parseBody(Context ctx, String rawBody, Class<T> type) {
        try {
            return mapper.readValue(rawBody, type);
        } catch (JsonProcessingException e) {
            throw new IllegalArgumentException("Malformed JSON request body: " + e.getOriginalMessage(), e);
        }
    }

    private String jsonOf(Object value) {
        try {
            return mapper.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Failed to serialize response", e);
        }
    }

    private void writeJson(Context ctx, int status, String body) {
        writeJson(ctx, status, body, null);
    }

    private void writeJson(Context ctx, int status, String body, String etagHeader) {
        ctx.status(status);
        if (etagHeader != null) {
            ctx.header("ETag", etagHeader);
        }
        ctx.contentType("application/json");
        ctx.result(body);
    }

    private void writeProblem(Context ctx, ProblemDetail problem) {
        ctx.status(problem.status());
        ctx.contentType("application/problem+json");
        ctx.result(jsonOf(problem));
    }
}
