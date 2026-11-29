package com.example.shipment.dto;

import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import jakarta.validation.ValidatorFactory;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;

import static org.assertj.core.api.Assertions.assertThat;

/** CC-9: a date MySQL cannot store is a 400 with fieldErrors, not a 409 from the INSERT. */
class CreateShipmentRequestTest {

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

    private static CreateShipmentRequest withDate(LocalDate date) {
        return new CreateShipmentRequest(7L, null, "DHL", null, null, date);
    }

    @Test
    void estimatedDeliveryDateBeyondYear9999IsInvalid() {
        assertThat(validator.validate(withDate(LocalDate.of(10000, 1, 1))))
                .extracting(v -> v.getPropertyPath().toString())
                .containsOnly("estimatedDeliveryDate");
    }

    @Test
    void ordinaryAndMissingDatesAreValid() {
        assertThat(validator.validate(withDate(LocalDate.now().plusDays(3)))).isEmpty();
        assertThat(validator.validate(withDate(LocalDate.of(9999, 12, 31)))).isEmpty();
        assertThat(validator.validate(withDate(null))).isEmpty();
    }

    @Test
    void pastDatesAreStillRejected() {
        assertThat(validator.validate(withDate(LocalDate.now().minusDays(1))))
                .extracting(ConstraintViolation::getMessage)
                .containsExactly("estimatedDeliveryDate cannot be in the past");
    }
}
