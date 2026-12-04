package com.example.common.validation;

import jakarta.validation.Constraint;
import jakarta.validation.ConstraintValidator;
import jakarta.validation.ConstraintValidatorContext;
import jakarta.validation.Payload;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import java.time.temporal.ChronoField;
import java.time.temporal.TemporalAccessor;

/**
 * Checks that a date's year is between minYear and maxYear (1900 to 9999 by default), so a year that MySQL cannot
 * store is a validation error instead of a failed INSERT. null is valid; add @NotNull if the field is required.
 */
@Documented
@Constraint(validatedBy = ValidDate.Validator.class)
@Target({ ElementType.FIELD, ElementType.METHOD, ElementType.PARAMETER, ElementType.TYPE_USE })
@Retention(RetentionPolicy.RUNTIME)
public @interface ValidDate {

    String message() default "must be a date between the years {minYear} and {maxYear}";

    int minYear() default 1900;

    int maxYear() default 9999;

    /** groups and payload are required on every validation annotation; not used here. */
    Class<?>[] groups() default {};

    Class<? extends Payload>[] payload() default {};

    /** TemporalAccessor is the common type of LocalDate, LocalDateTime, OffsetDateTime, ... */
    class Validator implements ConstraintValidator<ValidDate, TemporalAccessor> {
        private int minYear;
        private int maxYear;

        @Override
        public void initialize(ValidDate annotation) {
            this.minYear = annotation.minYear();
            this.maxYear = annotation.maxYear();
        }

        @Override
        public boolean isValid(TemporalAccessor value, ConstraintValidatorContext context) {
            // null is valid, and so is a type without a year (for example LocalTime)
            if (value == null || !value.isSupported(ChronoField.YEAR)) {
                return true;
            }
            int year = value.get(ChronoField.YEAR);
            return year >= minYear && year <= maxYear;
        }
    }
}
