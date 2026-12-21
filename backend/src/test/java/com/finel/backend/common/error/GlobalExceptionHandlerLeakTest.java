package com.finel.backend.common.error;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.sql.SQLException;
import java.util.NoSuchElementException;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

class GlobalExceptionHandlerLeakTest {
    private final GlobalExceptionHandler handler = new GlobalExceptionHandler();
    private final ObjectMapper mapper = new ObjectMapper();

    private String json(ResponseEntity<ErrorResponse> r) throws Exception { return mapper.writeValueAsString(r.getBody()); }

    private static void assertNoLeak(String json) {
        assertThat(json).doesNotContain("Exception", "java.", "org.", "com.finel", "SELECT", "select ", "psql", "jdbc",
                "stackTrace", "trace", "at com", "/api/", "/srv/", ".java");
    }

    @Test void internalErrorHidesSqlClassAndStack() throws Exception {
        var ex = new RuntimeException("could not execute statement [SELECT * FROM \"products\"] at /api/products",
                new SQLException("ERROR: relation \"products\" does not exist jdbc:postgresql://db/finel"));
        var r = handler.internalServerError(ex);
        assertThat(r.getStatusCode()).isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR);
        assertThat(json(r)).contains("Internal server error");
        assertNoLeak(json(r));
        assertThat(json(r)).doesNotContain("products", "relation");
    }
    @Test void nullPointerAlsoGeneric() throws Exception {
        var r = handler.internalServerError(new NullPointerException());
        assertThat(r.getStatusCode()).isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR);
        assertNoLeak(json(r));
    }
    @Test void conflictUsesOnlyDomainMessage() throws Exception {
        var r = handler.conflict(new DuplicateResourceException("이미 존재하는 카테고리입니다."));
        assertThat(r.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(json(r)).contains("이미 존재하는 카테고리입니다.");
        assertNoLeak(json(r));
    }
    @Test void notFoundUsesOnlyDomainMessage() throws Exception {
        var r = handler.notFound(new NoSuchElementException("상품을 찾을 수 없습니다."));
        assertThat(r.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(json(r)).contains("상품을 찾을 수 없습니다.");
        assertNoLeak(json(r));
    }
    @Test void illegalArgumentMessageIsPreserved() throws Exception {
        var r = handler.badRequest(new IllegalArgumentException("Only JPEG, PNG, WebP, or GIF images can be uploaded."));
        assertThat(r.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(json(r)).contains("Only JPEG, PNG, WebP, or GIF images can be uploaded.");
    }
    @Test void invalidImageWrappedCauseDoesNotLeak() throws Exception {
        var r = handler.badRequest(new IllegalArgumentException("Invalid image.", new java.io.IOException("Invalid dimensions")));
        assertThat(json(r)).contains("Invalid image.").doesNotContain("dimensions", "IOException");
    }
    @Test void typeMismatchGeneric() throws Exception {
        var r = handler.badRequest(new org.springframework.web.method.annotation.MethodArgumentTypeMismatchException(
                "abc", Integer.class, "id", null, new NumberFormatException("For input string: \"abc\"")));
        assertThat(json(r)).doesNotContain("abc", "NumberFormat", "Integer");
    }
}
