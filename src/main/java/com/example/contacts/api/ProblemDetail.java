package com.example.contacts.api;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.util.List;

/**
 * RFC 9457 Problem Details body ({@code application/problem+json}).
 * Standard members plus optional field-level {@code violations}
 * for validation errors.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record ProblemDetail(String type,
                            String title,
                            int status,
                            String detail,
                            String instance,
                            List<Violation> violations) {

    /** One field-level validation violation. */
    public record Violation(String field, String message) { }

    public static ProblemDetail of(int status, String title, String detail, String instance) {
        return new ProblemDetail("about:blank", title, status, detail, instance, null);
    }

    public static ProblemDetail withViolations(int status, String title, String detail,
                                               String instance, List<Violation> violations) {
        return new ProblemDetail("about:blank", title, status, detail, instance, violations);
    }
}
