package com.example.springapp.dto;

import com.example.springapp.models.Role;
import com.example.springapp.models.Users;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class DtoContractTest {

    private final ObjectMapper mapper = new ObjectMapper().registerModule(new JavaTimeModule())
            .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
    private final Validator validator = Validation.buildDefaultValidatorFactory().getValidator();

    @Test
    void userJsonMatchesContractAndNeverContainsThePassword() throws Exception {
        Users u = new Users("alice", "Alice A", "alice@scm.local", "$2a$10$secret", Role.FINANCE);
        u.setCreatedAt(Instant.parse("2026-11-16T10:00:00Z"));

        JsonNode json = mapper.readTree(mapper.writeValueAsString(UserResponse.from(u)));

        assertThat(json.fieldNames()).toIterable().containsExactlyInAnyOrder(
                "id", "fullName", "email", "role", "type", "isActive", "createdAt", "lastLoginAt", "supplierId");
        assertThat(json.get("role").asText()).isEqualTo("FINANCE");
        assertThat(json.get("type").asText()).isEqualTo("finance");
        assertThat(json.get("isActive").asBoolean()).isTrue();
        assertThat(json.get("createdAt").asText()).isEqualTo("2026-11-16T10:00:00Z");
        assertThat(json.toString()).doesNotContain("secret");
    }

    @Test
    void signupPasswordMustHaveAtLeast8Characters() {
        Set<ConstraintViolation<SignupRequest>> violations = validator.validate(
                new SignupRequest("newbie", "New Bie", "newbie@scm.local", "Short1!", null));
        assertThat(violations).extracting(v -> v.getPropertyPath().toString()).containsExactly("password");

        assertThat(validator.validate(new SignupRequest("newbie", "New Bie", "newbie@scm.local", "Long@1234", null)))
                .isEmpty();
    }

    @Test
    void signupRejectsInvalidUsernameAndEmail() {
        Set<ConstraintViolation<SignupRequest>> violations = validator.validate(
                new SignupRequest("bad id@x", "Name", "not-an-email", "Secret@123", null));
        assertThat(violations).extracting(v -> v.getPropertyPath().toString())
                .containsExactlyInAnyOrder("id", "email");
    }

    /** supplierId uses product-service's supplier id grammar: 1..50 of [A-Za-z0-9._-], not "." or ".."; "" clears. */
    @Test
    void supplierIdFollowsTheSupplierIdGrammarOfProductService() {
        for (String ok : List.of("", "SUP-1001", "acme.co", "a_b-c", "a", "...", ".a", "a..b", "x".repeat(50))) {
            assertThat(supplierIdErrors(ok)).as("'%s'", ok).isEmpty();
        }
        for (String bad : List.of(".", "..", "SUP 1001", " SUP-1001", "SUP/1001", "sup%2F1", "a;b", "\\", "caf\u00e9",
                "x".repeat(51))) {
            assertThat(supplierIdErrors(bad)).as("'%s'", bad).hasSize(2) // create and update, one message each
                    .allSatisfy(message -> assertThat(message).isIn(ValidationPatterns.SUPPLIER_ID_MESSAGE,
                            ValidationPatterns.SUPPLIER_ID_SIZE_MESSAGE));
        }
        assertThat(supplierIdErrors(".")).containsOnly(
                "supplierId may only contain letters, digits, '.', '_' and '-' and cannot be '.' or '..'");
    }

    /** The supplierId violations of a create and an update request carrying {@code supplierId}. */
    private List<String> supplierIdErrors(String supplierId) {
        CreateUserRequest create = new CreateUserRequest("acme", "Acme", "acme@scm.local", "Secret@123", "SUPPLIER",
                true, supplierId);
        UpdateUserRequest update = new UpdateUserRequest(null, null, null, null, supplierId);
        List<String> messages = new ArrayList<>();
        validator.validate(create).forEach(v -> {
            assertThat(v.getPropertyPath().toString()).isEqualTo("supplierId");
            messages.add(v.getMessage());
        });
        validator.validate(update).forEach(v -> {
            assertThat(v.getPropertyPath().toString()).isEqualTo("supplierId");
            messages.add(v.getMessage());
        });
        return messages;
    }

    @Test
    void passwordChangeAcceptsCamelCaseAliases() throws Exception {
        PasswordUpdateRequest req = mapper.readValue("{\"oldPassword\":\"a\",\"newPassword\":\"Secret@123\"}",
                PasswordUpdateRequest.class);
        assertThat(req.getOldpassword()).isEqualTo("a");
        assertThat(req.getNewpassword()).isEqualTo("Secret@123");
        assertThat(validator.validate(new PasswordUpdateRequest("old", "short"))).hasSize(1);
    }

    @Test
    void statusAcceptsActiveOrIsActive() throws Exception {
        assertThat(mapper.readValue("{\"active\":false}", StatusUpdateRequest.class).getActive()).isFalse();
        assertThat(mapper.readValue("{\"isActive\":true}", StatusUpdateRequest.class).getActive()).isTrue();
    }
}
