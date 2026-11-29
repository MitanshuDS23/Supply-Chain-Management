package com.example.billing.dto;

import com.example.billing.domain.InvoiceType;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import jakarta.validation.ValidatorFactory;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class CreateInvoiceRequestValidationTest {

    private static ValidatorFactory factory;
    private static Validator validator;

    @BeforeAll
    static void setUp() {
        factory = Validation.buildDefaultValidatorFactory();
        validator = factory.getValidator();
    }

    @AfterAll
    static void tearDown() {
        factory.close();
    }

    private static Set<ConstraintViolation<CreateInvoiceRequest>> validate(LocalDate dueDate) {
        return validator.validate(new CreateInvoiceRequest(InvoiceType.SALES, "customer", new BigDecimal("100"),
                null, null, null, dueDate, null));
    }

    @Test
    void dueDateBeyondWhatMySqlCanStoreIsAValidationError() {
        // "+10000-01-01" parses as a LocalDate but MySQL DATE stops at 9999-12-31 (was a 409 at INSERT time)
        assertThat(validate(LocalDate.of(10000, 1, 1)))
                .singleElement()
                .satisfies(v -> assertThat(v.getPropertyPath().toString()).isEqualTo("dueDate"));
        assertThat(validate(LocalDate.of(1899, 12, 31))).hasSize(1);
    }

    @Test
    void ordinaryOrMissingDueDateIsValid() {
        assertThat(validate(LocalDate.of(2027, 1, 1))).isEmpty();
        assertThat(validate(LocalDate.of(9999, 12, 31))).isEmpty();
        assertThat(validate(null)).isEmpty();
    }
}
