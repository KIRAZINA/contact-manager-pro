package com.example.contacts.api;

/**
 * Static OpenAPI 3.1 document served at {@code GET /api/v1/openapi.json}.
 * Kept in sync manually with {@link ContactApiServer}'s routes.
 */
public final class OpenApiSpec {

    private OpenApiSpec() { }

    public static final String JSON = """
            {
              "openapi": "3.1.0",
              "info": {
                "title": "Contact Manager Pro API",
                "version": "1.0-SNAPSHOT",
                "description": "REST adapter over the Contact Manager domain. Errors use RFC 9457 Problem Details. Mutations are undoable via /commands/undo and audited to the SSE stream."
              },
              "servers": [{"url": "/api/v1"}],
              "paths": {
                "/health": {
                  "get": {
                    "summary": "Health check",
                    "responses": {"200": {"description": "OK", "content": {"application/json": {"schema": {"$ref": "#/components/schemas/Health"}}}}}
                  }
                },
                "/contacts": {
                  "get": {
                    "summary": "List/search/filter contacts",
                    "parameters": [
                      {"name": "q", "in": "query", "schema": {"type": "string"}},
                      {"name": "status", "in": "query", "schema": {"type": "string", "enum": ["ACTIVE", "ARCHIVED"]}},
                      {"name": "from", "in": "query", "description": "Created-from date (YYYY-MM-DD)", "schema": {"type": "string", "format": "date"}},
                      {"name": "to", "in": "query", "description": "Created-to date (YYYY-MM-DD)", "schema": {"type": "string", "format": "date"}},
                      {"name": "sortBy", "in": "query", "schema": {"type": "string", "enum": ["firstName", "lastName", "createdAt"]}}
                    ],
                    "responses": {"200": {"description": "Contacts", "content": {"application/json": {"schema": {"type": "array", "items": {"$ref": "#/components/schemas/ContactResponse"}}}}}, "400": {"$ref": "#/components/responses/Problem"}}
                  },
                  "post": {
                    "summary": "Create contact",
                    "parameters": [{"$ref": "#/components/parameters/IdempotencyKey"}],
                    "requestBody": {"required": true, "content": {"application/json": {"schema": {"$ref": "#/components/schemas/ContactRequest"}}}},
                    "responses": {
                      "201": {"description": "Created", "headers": {"Location": {"schema": {"type": "string"}}, "ETag": {"$ref": "#/components/headers/ETag"}}, "content": {"application/json": {"schema": {"$ref": "#/components/schemas/ContactResponse"}}}},
                      "409": {"$ref": "#/components/responses/Problem"},
                      "422": {"$ref": "#/components/responses/Problem"}
                    }
                  }
                },
                "/contacts/{id}": {
                  "parameters": [{"$ref": "#/components/parameters/ContactId"}],
                  "get": {
                    "summary": "Get contact (current or point-in-time snapshot)",
                    "parameters": [{"name": "asOf", "in": "query", "description": "ISO-8601 LocalDateTime for a historical snapshot", "schema": {"type": "string", "format": "date-time"}}],
                    "responses": {
                      "200": {"description": "Contact", "headers": {"ETag": {"$ref": "#/components/headers/ETag"}}, "content": {"application/json": {"schema": {"$ref": "#/components/schemas/ContactResponse"}}}},
                      "400": {"$ref": "#/components/responses/Problem"},
                      "404": {"$ref": "#/components/responses/Problem"}
                    }
                  },
                  "put": {
                    "summary": "Replace contact (requires If-Match)",
                    "parameters": [{"$ref": "#/components/parameters/IfMatch"}],
                    "requestBody": {"required": true, "content": {"application/json": {"schema": {"$ref": "#/components/schemas/ContactRequest"}}}},
                    "responses": {
                      "200": {"description": "Updated", "headers": {"ETag": {"$ref": "#/components/headers/ETag"}}, "content": {"application/json": {"schema": {"$ref": "#/components/schemas/ContactResponse"}}}},
                      "404": {"$ref": "#/components/responses/Problem"},
                      "412": {"$ref": "#/components/responses/Problem"},
                      "422": {"$ref": "#/components/responses/Problem"},
                      "428": {"$ref": "#/components/responses/Problem"}
                    }
                  },
                  "delete": {
                    "summary": "Delete contact",
                    "responses": {"204": {"description": "Deleted"}, "404": {"$ref": "#/components/responses/Problem"}}
                  }
                },
                "/contacts/import": {
                  "post": {
                    "summary": "Import contacts from a raw CSV body",
                    "parameters": [{"name": "dryRun", "in": "query", "description": "Validate and deduplicate without persisting", "schema": {"type": "boolean", "default": false}}],
                    "requestBody": {"required": true, "content": {"text/csv": {"schema": {"type": "string"}}, "text/plain": {"schema": {"type": "string"}}}},
                    "responses": {
                      "201": {"description": "Imported", "content": {"application/json": {"schema": {"$ref": "#/components/schemas/ImportResult"}}}},
                      "200": {"description": "Dry-run preview", "content": {"application/json": {"schema": {"$ref": "#/components/schemas/ImportResult"}}}},
                      "400": {"$ref": "#/components/responses/Problem"}
                    }
                  }
                },
                "/contacts/batch-delete": {
                  "post": {
                    "summary": "Delete multiple contacts by id (single undoable action)",
                    "requestBody": {"required": true, "content": {"application/json": {"schema": {"$ref": "#/components/schemas/BatchDeleteRequest"}}}},
                    "responses": {"200": {"description": "Deleted ids and count", "content": {"application/json": {"schema": {"$ref": "#/components/schemas/BatchDeleteResponse"}}}}}
                  }
                },
                "/contacts/{id}/archive": {
                  "post": {
                    "summary": "Archive contact",
                    "parameters": [{"$ref": "#/components/parameters/ContactId"}],
                    "responses": {"200": {"description": "Archived", "headers": {"ETag": {"$ref": "#/components/headers/ETag"}}, "content": {"application/json": {"schema": {"$ref": "#/components/schemas/ContactResponse"}}}}, "404": {"$ref": "#/components/responses/Problem"}}
                  }
                },
                "/contacts/{id}/restore": {
                  "post": {
                    "summary": "Restore archived contact",
                    "parameters": [{"$ref": "#/components/parameters/ContactId"}],
                    "responses": {"200": {"description": "Restored", "headers": {"ETag": {"$ref": "#/components/headers/ETag"}}, "content": {"application/json": {"schema": {"$ref": "#/components/schemas/ContactResponse"}}}}, "404": {"$ref": "#/components/responses/Problem"}}
                  }
                },
                "/commands/status": {
                  "get": {
                    "summary": "Undo/redo stack status",
                    "responses": {"200": {"description": "Stack status", "content": {"application/json": {"schema": {"$ref": "#/components/schemas/CommandStackStatus"}}}}}
                  }
                },
                "/commands/undo": {
                  "post": {
                    "summary": "Undo last action",
                    "responses": {"200": {"description": "Stack status after undo", "content": {"application/json": {"schema": {"$ref": "#/components/schemas/CommandStackStatus"}}}}, "409": {"$ref": "#/components/responses/Problem"}}
                  }
                },
                "/commands/redo": {
                  "post": {
                    "summary": "Redo last undone action",
                    "responses": {"200": {"description": "Stack status after redo", "content": {"application/json": {"schema": {"$ref": "#/components/schemas/CommandStackStatus"}}}}, "409": {"$ref": "#/components/responses/Problem"}}
                  }
                },
                "/audit/stream": {
                  "get": {
                    "summary": "Real-time audit event stream (Server-Sent Events)",
                    "description": "Emits 'audit' events carrying AuditEvent JSON as mutations execute, undo, or redo.",
                    "responses": {"200": {"description": "SSE stream", "content": {"text/event-stream": {"schema": {"$ref": "#/components/schemas/AuditEvent"}}}}}
                  }
                }
              },
              "components": {
                "parameters": {
                  "ContactId": {"name": "id", "in": "path", "required": true, "schema": {"type": "string", "format": "uuid"}},
                  "IfMatch": {"name": "If-Match", "in": "header", "required": true, "description": "Current contact ETag (required for PUT)", "schema": {"type": "string"}},
                  "IdempotencyKey": {"name": "Idempotency-Key", "in": "header", "required": false, "description": "Optional idempotency key for safe POST retries", "schema": {"type": "string"}}
                },
                "headers": {
                  "ETag": {"description": "Strong ETag of the contact representation", "schema": {"type": "string"}}
                },
                "responses": {
                  "Problem": {"description": "RFC 9457 Problem Details", "content": {"application/problem+json": {"schema": {"$ref": "#/components/schemas/ProblemDetail"}}}}
                },
                "schemas": {
                  "Health": {"type": "object", "properties": {"status": {"type": "string"}, "version": {"type": "string"}}},
                  "Address": {"type": "object", "properties": {"street": {"type": ["string", "null"]}, "city": {"type": ["string", "null"]}, "region": {"type": ["string", "null"]}, "postalCode": {"type": ["string", "null"]}, "country": {"type": ["string", "null"]}}},
                  "ContactRequest": {"type": "object", "required": ["firstName", "lastName"], "properties": {"firstName": {"type": "string"}, "lastName": {"type": "string"}, "phones": {"type": "array", "items": {"type": "string"}}, "emails": {"type": "array", "items": {"type": "string"}}, "address": {"anyOf": [{"$ref": "#/components/schemas/Address"}, {"type": "null"}]}, "status": {"type": "string"}}},
                  "ContactResponse": {"type": "object", "properties": {"id": {"type": "string", "format": "uuid"}, "firstName": {"type": "string"}, "lastName": {"type": "string"}, "phones": {"type": "array", "items": {"type": "string"}}, "emails": {"type": "array", "items": {"type": "string"}}, "address": {"anyOf": [{"$ref": "#/components/schemas/Address"}, {"type": "null"}]}, "status": {"type": "string", "enum": ["ACTIVE", "ARCHIVED"]}, "createdAt": {"type": "string"}, "updatedAt": {"type": "string"}, "etag": {"type": "string", "description": "Strong ETag without surrounding quotes"}}},
                  "BatchDeleteRequest": {"type": "object", "required": ["ids"], "properties": {"ids": {"type": "array", "items": {"type": "string", "format": "uuid"}}}},
                  "BatchDeleteResponse": {"type": "object", "properties": {"ids": {"type": "array", "items": {"type": "string", "format": "uuid"}}, "count": {"type": "integer"}}},
                  "CommandStackStatus": {"type": "object", "properties": {"canUndo": {"type": "boolean"}, "canRedo": {"type": "boolean"}, "undoStackSize": {"type": "integer"}, "redoStackSize": {"type": "integer"}}},
                  "ImportResult": {"type": "object", "properties": {"dryRun": {"type": "boolean"}, "acceptedCount": {"type": "integer"}, "skippedCount": {"type": "integer"}, "duplicateCount": {"type": "integer"}, "withinFileDuplicates": {"type": "integer"}, "againstExistingDuplicates": {"type": "integer"}, "acceptedPreview": {"type": "array", "items": {"$ref": "#/components/schemas/ContactResponse"}}, "skippedRows": {"type": "array", "items": {"$ref": "#/components/schemas/RowSkip"}}, "duplicates": {"type": "array", "items": {"$ref": "#/components/schemas/Duplicate"}}}},
                  "RowSkip": {"type": "object", "properties": {"rowNumber": {"type": "integer"}, "reason": {"type": "string"}}},
                  "Duplicate": {"type": "object", "properties": {"matchKey": {"type": "string"}, "matchedContactId": {"type": "string"}}},
                  "AuditEvent": {"type": "object", "properties": {"timestamp": {"type": "string"}, "action": {"type": "string"}, "command": {"type": "string"}, "detail": {"type": "string"}}},
                  "Violation": {"type": "object", "properties": {"field": {"type": "string"}, "message": {"type": "string"}}},
                  "ProblemDetail": {"type": "object", "properties": {"type": {"type": "string"}, "title": {"type": "string"}, "status": {"type": "integer"}, "detail": {"type": "string"}, "instance": {"type": "string"}, "violations": {"type": "array", "items": {"$ref": "#/components/schemas/Violation"}}}}
                }
              }
            }
            """;
}
