package com.example.procurement.service;

import com.example.common.web.ApiException;
import com.example.common.web.ConflictException;
import com.example.common.web.ServiceUnavailableException;
import com.example.procurement.client.InventoryClient;
import com.example.procurement.client.StockChangeRequest;
import com.example.procurement.client.StockOperationVoidResult;
import com.example.procurement.client.VoidStockOperationRequest;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/**
 * Adds received goods to the stock in inventory-service: either every line of a receipt is booked, or none.
 *
 * <p>Every receipt attempt gets a fresh random key, and line i is booked as stock operation
 * {@code rcv-<key>-<i>}. inventory-service applies an operation id only once and can undo ("void") it by that
 * id. If any line fails (also on a timeout or a 5xx, where nobody knows what happened), every line of the
 * attempt is voided (POST /inventory/operations/void), last line first: booked restocks are taken back, and
 * the other lines can no longer be booked late.
 *
 * <p>A void can fail too. That matters only for a line that may have been booked: one that inventory-service
 * confirmed (2xx), or the failing line when its outcome is unknown (no response, or a 5xx). The void of such
 * a line is tried again a few times; if it still fails, it is logged as "COMPENSATION FAILED" with what to
 * check and what to run again by hand. A line that was rejected with a 4xx or never sent booked nothing:
 * when its void fails, that is logged at ERROR too, with the note that nothing needs to be corrected.
 */
@Component
@Slf4j
@RequiredArgsConstructor
public class InventoryRestocker {

    /** Pauses before the 1st and the 2nd retry of a failed void. Only a line that may have been booked is retried. */
    static final List<Long> VOID_RETRY_BACKOFF_MS = List.of(500L, 1_500L);

    /**
     * No retry is started once voiding an attempt has taken this long, so a failing inventory-service cannot
     * keep the PO row locked and the request waiting for minutes. Every line still gets its first void.
     */
    static final long VOID_RETRY_BUDGET_MS = 15_000;

    /** One product and the quantity to add to its stock. */
    public record StockLine(Long productId, int quantity) {
    }

    /** One receipt attempt. Line i is booked as stock operation {@code rcv-<attemptKey>-<i>}. */
    public record RestockAttempt(String poNumber, String attemptKey, List<StockLine> lines) {

        public RestockAttempt {
            // keep an own copy of the lines that nobody can change afterwards
            lines = List.copyOf(lines);
        }

        public String operationId(int lineIndex) {
            return "rcv-" + attemptKey + "-" + lineIndex;
        }
    }

    /**
     * What voiding an attempt achieved.
     *
     * @param reversed       booked restocks that were taken back
     * @param failed         lines that may have been booked and could not be voided; they were logged as
     *                       COMPENSATION FAILED, to be corrected by hand
     * @param failedUnbooked lines that were never booked (rejected or never sent) and whose void failed:
     *                       harmless, nothing to correct
     */
    public record VoidOutcome(int reversed, int failed, int failedUnbooked) {
    }

    /** How far one line of a receipt attempt got. This decides whether it can have changed the stock. */
    enum LineState {
        /** inventory-service answered 2xx: the restock is booked. */
        CONFIRMED,
        /** The call failed without a clear answer (no response, or a 5xx): the restock may have been booked. */
        UNKNOWN,
        /** inventory-service answered with a 4xx: its transaction rolled back, nothing was booked. */
        REJECTED,
        /** Never sent, because an earlier line failed. */
        NOT_SENT;

        boolean mayBeBooked() {
            return this == CONFIRMED || this == UNKNOWN;
        }
    }

    private final InventoryClient inventoryClient;

    /**
     * Books every line in inventory-service, one after the other.
     *
     * @return the attempt, so the caller can void it if its own transaction rolls back afterwards
     * @throws ConflictException if inventory-service rejected a restock (e.g. over capacity, unknown product)
     * @throws ServiceUnavailableException if inventory-service could not be reached or failed
     */
    public RestockAttempt restockAll(String poNumber, List<StockLine> lines) {
        RestockAttempt attempt = new RestockAttempt(poNumber, UUID.randomUUID().toString(), lines);
        for (int i = 0; i < attempt.lines().size(); i++) {
            restockLine(attempt, i);
        }
        return attempt;
    }

    /** Books one line. If the call fails, every line of the attempt is voided and the error is thrown. */
    private void restockLine(RestockAttempt attempt, int lineIndex) {
        String poNumber = attempt.poNumber();
        StockLine line = attempt.lines().get(lineIndex);
        String operationId = attempt.operationId(lineIndex);
        try {
            inventoryClient.restock(line.productId(), new StockChangeRequest(line.quantity(), performedBy(poNumber),
                    "Goods received against purchase order " + poNumber, operationId));
        } catch (RuntimeException e) {
            int status = DownstreamErrors.status(e);
            String detail = DownstreamErrors.message(e);
            Progress progress = Progress.failedAt(lineIndex, status);
            log.warn("Restock of product {} x{} for {} (operation {}) failed (status {}): {}; the line was {}. "
                    + "Voiding all {} line(s) of this receipt", line.productId(), line.quantity(), poNumber,
                    operationId, status, detail, progress.describe(lineIndex), attempt.lines().size());
            VoidOutcome outcome = voidLines(attempt, progress);
            throw restockError(poNumber, line, status, detail, outcome);
        }
    }

    /**
     * Voids every stock operation of a completed attempt (every line was booked), last line first. Used when
     * the receipt transaction rolls back after the restock. A void that fails is logged at ERROR, to be
     * corrected by hand, and does not stop the other voids.
     */
    public VoidOutcome voidAll(RestockAttempt attempt) {
        return voidLines(attempt, Progress.completed(attempt));
    }

    /**
     * True when a restock that failed with {@code status} may still have been booked: no response (-1), a 5xx,
     * or an unexpected status that is not an error. Only a 4xx is a clear "no": inventory-service rolled its
     * transaction back.
     */
    static boolean mayBeBooked(int status) {
        boolean clearlyRejected = status >= 400 && status < 500;
        return !clearlyRejected;
    }

    /**
     * True when a failed void is worth trying again: no response (-1), a 5xx, or a 409 "please retry" (the row
     * was locked or changed by another request at that moment).
     */
    static boolean isRetryable(int status, String detail) {
        boolean noResponse = status < 0;
        boolean serverError = status >= 500;
        if (noResponse || serverError) {
            return true;
        }
        return status == 409 && detail != null && detail.toLowerCase(Locale.ROOT).contains("please retry");
    }

    /** Voids every line of the attempt, last line first, and counts how the voids ended. */
    private VoidOutcome voidLines(RestockAttempt attempt, Progress progress) {
        long retryDeadline = nowMillis() + VOID_RETRY_BUDGET_MS;
        int reversed = 0;
        int failed = 0;
        int failedUnbooked = 0;
        for (int i = attempt.lines().size() - 1; i >= 0; i--) {
            StockLine line = attempt.lines().get(i);
            String operationId = attempt.operationId(i);
            // Only the void of a line that may have been booked is retried.
            boolean mayBeBooked = progress.stateOf(i).mayBeBooked();
            LineVoid result = voidLine(attempt, i, mayBeBooked, retryDeadline);
            if (result.failure() == null) {
                if (result.reversed()) {
                    reversed++;
                    log.info("Reversed restock {} of product {} x{} for {}", operationId, line.productId(),
                            line.quantity(), attempt.poNumber());
                }
            } else if (mayBeBooked) {
                failed++;
                logCompensationFailed(attempt, i, progress, result);
            } else {
                failedUnbooked++;
                logVoidFailedButNothingBooked(attempt, i, progress, result);
            }
        }
        return new VoidOutcome(reversed, failed, failedUnbooked);
    }

    /** The void of a line that may be booked failed: the stock may be wrong, so the log says how to correct it. */
    private void logCompensationFailed(RestockAttempt attempt, int lineIndex, Progress progress, LineVoid result) {
        StockLine line = attempt.lines().get(lineIndex);
        String operationId = attempt.operationId(lineIndex);
        int status = DownstreamErrors.status(result.failure());
        String detail = DownstreamErrors.message(result.failure());
        log.error("COMPENSATION FAILED for {}: could not void stock operation {} (restock of product {} x{}, "
                + "which was {}) after {} attempt(s) (status {}: {}). The restock may still be booked. Manual "
                + "reconciliation: check scm_inventory.stock_operations for operation_id '{}' (status APPLIED "
                + "= still booked) and re-run POST /inventory/operations/void with operationId '{}' and "
                + "productId {}. The void is idempotent: it reverses a booked restock and otherwise makes sure "
                + "a late one is refused.", attempt.poNumber(), operationId, line.productId(), line.quantity(),
                progress.describe(lineIndex), result.tries(), status, detail, operationId, operationId,
                line.productId());
    }

    /** The void of a line that booked nothing failed: no stock changed, so nothing has to be corrected. */
    private void logVoidFailedButNothingBooked(RestockAttempt attempt, int lineIndex, Progress progress,
            LineVoid result) {
        StockLine line = attempt.lines().get(lineIndex);
        String operationId = attempt.operationId(lineIndex);
        int status = DownstreamErrors.status(result.failure());
        String detail = DownstreamErrors.message(result.failure());
        log.error("Could not void stock operation {} for {} (restock of product {} x{}) (status {}: {}). "
                + "Nothing was booked for {}: the restock was {}, so no stock changed and no correction is "
                + "needed.", operationId, attempt.poNumber(), line.productId(), line.quantity(), status, detail,
                operationId, progress.describe(lineIndex));
    }

    /**
     * Voids one line. With {@code retry}, a failure that is worth retrying is tried again after each pause of
     * {@link #VOID_RETRY_BACKOFF_MS}, as long as the retry would start before {@code retryDeadline}.
     */
    private LineVoid voidLine(RestockAttempt attempt, int index, boolean retry, long retryDeadline) {
        StockLine line = attempt.lines().get(index);
        String operationId = attempt.operationId(index);
        int tries = 1;
        while (true) {
            try {
                StockOperationVoidResult result = inventoryClient.voidOperation(
                        new VoidStockOperationRequest(operationId, line.productId()));
                boolean reversed = result != null && result.applied();
                return new LineVoid(reversed, null, tries);
            } catch (RuntimeException e) {
                int status = DownstreamErrors.status(e);
                String detail = DownstreamErrors.message(e);
                if (!shouldRetryVoid(retry, tries, status, detail, retryDeadline)) {
                    return new LineVoid(false, e, tries);
                }
                long backoff = VOID_RETRY_BACKOFF_MS.get(tries - 1);
                log.warn("Void of stock operation {} (restock of product {} x{} for {}) failed (status {}: {}); "
                        + "retrying in {} ms", operationId, line.productId(), line.quantity(), attempt.poNumber(),
                        status, detail, backoff);
                if (!pause(backoff)) {
                    return new LineVoid(false, e, tries);
                }
            }
            tries++;
        }
    }

    /**
     * Decides whether a failed void is tried once more: only when retrying is wanted for the line, a retry is
     * left, the failure is one that can go away by itself, and the retry would still start before the deadline.
     */
    private boolean shouldRetryVoid(boolean retry, int tries, int status, String detail, long retryDeadline) {
        if (!retry) {
            return false;
        }
        boolean retryLeft = tries <= VOID_RETRY_BACKOFF_MS.size();
        if (!retryLeft) {
            return false;
        }
        if (!isRetryable(status, detail)) {
            return false;
        }
        return nowMillis() + VOID_RETRY_BACKOFF_MS.get(tries - 1) < retryDeadline;
    }

    /** A clock in milliseconds that only moves forward, used for the retry deadline (replaced in tests). */
    long nowMillis() {
        return TimeUnit.NANOSECONDS.toMillis(System.nanoTime());
    }

    /** Waits before a retry; false if the thread was interrupted, which ends the retries (replaced in tests). */
    boolean pause(long millis) {
        try {
            Thread.sleep(millis);
            return true;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    /**
     * How the void of one line ended: {@code reversed} is true when a booked restock was taken back,
     * {@code failure} is the last error if the void failed (null if it worked), and {@code tries} is how
     * many times it was tried.
     */
    private record LineVoid(boolean reversed, RuntimeException failure, int tries) {
    }

    /**
     * How far an attempt got: the lines before {@code failedIndex} were confirmed, the line at
     * {@code failedIndex} failed with {@code failedStatus}, and the lines after it were never sent.
     */
    private record Progress(int failedIndex, int failedStatus) {

        /** No line failed: every line counts as confirmed. */
        static Progress completed(RestockAttempt attempt) {
            return new Progress(attempt.lines().size(), 0);
        }

        static Progress failedAt(int index, int status) {
            return new Progress(index, status);
        }

        LineState stateOf(int index) {
            if (index < failedIndex) {
                return LineState.CONFIRMED;
            }
            if (index > failedIndex) {
                return LineState.NOT_SENT;
            }
            if (mayBeBooked(failedStatus)) {
                return LineState.UNKNOWN;
            }
            return LineState.REJECTED;
        }

        /** What happened to the line, in words for the log. */
        String describe(int index) {
            return switch (stateOf(index)) {
                case CONFIRMED -> "confirmed by inventory-service";
                case UNKNOWN -> "sent without a definite answer (status " + failedStatus + "), so it may have been booked";
                case REJECTED -> "rejected by inventory-service with status " + failedStatus;
                case NOT_SENT -> "never sent";
            };
        }
    }

    /** The name written into the stock ledger for the restock: the purchase order, not a user. */
    private static String performedBy(String poNumber) {
        return "po:" + poNumber;
    }

    /**
     * Builds the error for the client. It counts only lines that may have been booked: the ones that were
     * taken back, and the ones whose void failed and were logged. When there are neither, nothing was booked.
     */
    private static ApiException restockError(String poNumber, StockLine line, int status, String detail,
            VoidOutcome outcome) {
        String message = "Restock of product " + line.productId() + " failed: " + detail + ". ";
        if (outcome.reversed() > 0) {
            message += outcome.reversed() + " already restocked line(s) were reversed; ";
        }
        if (outcome.failed() > 0) {
            message += outcome.failed() + " line(s) could not be reversed and were logged for reconciliation; ";
        }
        if (outcome.reversed() == 0 && outcome.failed() == 0) {
            message += "No stock was booked; ";
        }
        message += "purchase order " + poNumber + " is unchanged";

        // inventory-service said no for a business reason (over capacity, no inventory record, invalid
        // request): 409. An outage, or an authentication or infrastructure problem: 503.
        boolean rejectedByInventory = status == 400 || status == 404 || status == 409 || status == 422;
        if (rejectedByInventory) {
            return new ConflictException(message);
        }
        return new ServiceUnavailableException(message);
    }
}
