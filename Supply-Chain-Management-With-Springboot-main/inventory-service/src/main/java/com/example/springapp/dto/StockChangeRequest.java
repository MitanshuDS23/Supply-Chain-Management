package com.example.springapp.dto;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

/**
 * Body of restock / reduce / release.
 * <ul>
 * <li>{@code performedBy} is used only when the caller is another service (role SERVICE) acting for a user;
 * for everybody else the caller's own username is recorded.</li>
 * <li>{@code transactionType} is read only by reduce: SALE (the default) counts towards the sales rate,
 * ADJUSTMENT (for example undoing a booked receipt) and DAMAGED (write-off) do not.</li>
 * <li>{@code operationId} is optional. With it the change is applied at most once (a repeated call changes
 * nothing) and POST /inventory/operations/void can undo it by this id.</li>
 * </ul>
 */
public record StockChangeRequest(
        @NotNull @Positive Integer quantity,
        @Size(max = 100) String performedBy,
        @Size(max = 500) String notes,
        @Pattern(regexp = "(?i)SALE|ADJUSTMENT|DAMAGED", message = "must be SALE, ADJUSTMENT or DAMAGED")
        String transactionType,
        @Size(max = 100) @Pattern(regexp = OPERATION_ID_PATTERN, message = OPERATION_ID_MESSAGE)
        String operationId) {

    /** Allowed characters of an operationId (also used by POST /inventory/operations/void). */
    public static final String OPERATION_ID_PATTERN = "[A-Za-z0-9:._-]+";
    public static final String OPERATION_ID_MESSAGE = "may only contain letters, digits and the characters : . _ -";

    public StockChangeRequest(Integer quantity, String performedBy, String notes) {
        this(quantity, performedBy, notes, null, null);
    }

    public StockChangeRequest(Integer quantity, String performedBy, String notes, String transactionType) {
        this(quantity, performedBy, notes, transactionType, null);
    }
}
