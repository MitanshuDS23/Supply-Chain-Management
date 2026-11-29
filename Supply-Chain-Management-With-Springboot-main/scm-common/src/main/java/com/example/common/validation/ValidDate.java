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
 * The date (LocalDate, LocalDateTime, OffsetDateTime, ...) must fall between {@link #minYear()} and
 * {@link #maxYear()}. Java accepts years far beyond what MySQL DATE/DATETIME columns can store; without
 * this check such a value fails at INSERT time instead of being reported as a validation error.
 * Null is valid (combine with {@code @NotNull} if required).
 */
@Documented
@Constraint(validatedBy = ValidDate.Validator.class)
@Target({ ElementType.FIELD, ElementType.METHOD, ElementType.PARAMETER, ElementType.TYPE_USE })
@Retention(RetentionPolicy.RUNTIME)
public @interface ValidDate {

    String message() default "must be a date between the years {minYear} and {maxYear}";

    int minYear() default 1900;

    int maxYear() default 9999;

    Class<?>[] groups() default {};

    Class<? extends Payload>[] payload() default {};

    class Validator implements ConstraintValidator<ValidDate, TemporalAccessor> {
        private int min;
        private int max;

        @Override
        public void initialize(ValidDate annotation) {
            this.min = annotation.minYear();
            this.max = annotation.maxYear();
        }

        @Override
        public boolean isValid(TemporalAccessor value, ConstraintValidatorContext context) {
            if (value == null || !value.isSupported(ChronoField.YEAR)) {
                return true;
            }
            int year = value.get(ChronoField.YEAR);
            return year >= min && year <= max;
        }
    }
}
