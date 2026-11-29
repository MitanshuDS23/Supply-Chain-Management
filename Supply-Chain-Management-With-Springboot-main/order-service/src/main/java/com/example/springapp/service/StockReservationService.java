package com.example.springapp.service;

import com.example.common.web.ApiException;
import com.example.common.web.ConflictException;
import com.example.common.web.ServiceUnavailableException;
import com.example.springapp.client.InventoryClient;
import com.example.springapp.client.StockChangeRequest;
import com.example.springapp.client.VoidOperationRequest;
import com.example.springapp.client.VoidOperationResponse;
import feign.FeignException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.UUID;

/**
 * All stock changes that order-service makes in inventory-service (with its own SERVICE token), and the
 * "undo" that keeps the stock correct when an order with several lines fails half-way.
 *
 * <p>Every attempt (placing, cancelling or deleting one order) is a {@link Batch} with one random key. Each
 * line of the attempt gets its own operationId: {@code <prefix>-<uuid>-<lineIndex>}. inventory-service applies
 * an operationId only once and can "void" it by that id, whether the original call succeeded, failed or is
 * still on its way. So when any line fails (also on a timeout or a 5xx, where nobody knows what happened),
 * every line of the attempt is voided, last line first, instead of guessing which lines were applied.
 */
@Service
@Slf4j
@RequiredArgsConstructor
public class StockReservationService {

    private static final String INVENTORY = "inventory-service";

    /** The name written into the stock ledger for every change made for an order: never the customer's username. */
    static final String PERFORMED_BY = "order-service";
    static final String RESERVE_NOTES = "Reserved for a new order";

    /** operationId prefixes: reservation for a new order, release for a cancellation or a deletion. */
    public static final String RESERVE = "rsv";
    public static final String CANCEL = "cnl";
    public static final String DELETE = "del";

    private final InventoryClient inventoryClient;

    /** One line of an order the way inventory-service needs it: which product and how many. */
    public record Line(Long productId, int quantity) {
    }

    /**
     * The stock operations of one attempt. The lines are set once, when the attempt starts; line {@code i}
     * has the operationId {@code key + "-" + i}. A batch can be used only once (inventory-service would take
     * a second use of the same ids for a repeat and change nothing) and must not be shared between threads.
     */
    public static final class Batch {
        private final String key;
        private List<Line> lines = List.of();
        private boolean begun;
        private boolean started;
        private boolean voided;
        private int confirmed;

        private Batch(String key) {
            this.key = key;
        }

        public String key() {
            return key;
        }

        public List<Line> lines() {
            return lines;
        }

        public String operationId(int lineIndex) {
            return key + "-" + lineIndex;
        }

        /** True once a call of this attempt may have reached inventory-service. */
        public boolean started() {
            return started;
        }

        public boolean voided() {
            return voided;
        }

        /** Lines inventory-service confirmed (2xx). */
        public int confirmed() {
            return confirmed;
        }

        /** Sets the lines of the attempt. Fails when the batch was used before. */
        private void begin(List<Line> attemptLines) {
            if (begun) {
                throw new IllegalStateException("Stock operation batch " + key + " was already used");
            }
            begun = true;
            lines = List.copyOf(attemptLines);
            started = !lines.isEmpty();
        }
    }

    /** A new attempt with a fresh random key, e.g. {@code cnl-<uuid>}. */
    public Batch newBatch(String prefix) {
        return new Batch(prefix + "-" + UUID.randomUUID());
    }

    /**
     * Reserves the stock of every line, or of none. When one line fails, every line of the attempt is voided
     * and the error is thrown on: 409 for too little stock, 409 when the product has no inventory record,
     * 503 when inventory-service is down or did not answer in time.
     *
     * @return the attempt, all lines reserved; void it with {@link #voidAll} if the order is not saved
     */
    public Batch reserveAll(List<Line> lines) {
        Batch batch = newBatch(RESERVE);
        batch.begin(lines);
        for (int i = 0; i < batch.lines.size(); i++) {
            reserveLine(batch, i);
        }
        return batch;
    }

    /** Reserves one line. On any failure the whole attempt is voided before the error is thrown. */
    private void reserveLine(Batch batch, int lineIndex) {
        Line line = batch.lines.get(lineIndex);
        String operationId = batch.operationId(lineIndex);
        try {
            inventoryClient.reduceStock(line.productId(),
                    new StockChangeRequest(line.quantity(), PERFORMED_BY, RESERVE_NOTES, operationId));
            batch.confirmed++;
        } catch (FeignException e) {
            log.warn("Reserving {} x product {} failed (status {}, operation {}); voiding all {} line(s) of {}",
                    line.quantity(), line.productId(), e.status(), operationId, batch.lines.size(), batch.key);
            voidAll(batch, "order placement failed");
            throw reserveError(line, e);
        } catch (RuntimeException e) {
            log.error("Reserving {} x product {} failed unexpectedly (operation {}); voiding all {} line(s) of {}",
                    line.quantity(), line.productId(), operationId, batch.lines.size(), batch.key, e);
            voidAll(batch, "order placement failed");
            throw new ServiceUnavailableException("Cannot reserve stock for product " + line.productId()
                    + ": " + INVENTORY + " is unavailable");
        }
    }

    /**
     * Gives back the stock of a cancelled or deleted order, as the attempt {@code batch} (from
     * {@link #newBatch}). A line whose inventory record no longer exists (404) is skipped. Any other failure
     * voids every line of the attempt and is thrown on as an API error. If the caller's own work fails after
     * this method has returned, the caller undoes the releases with {@link #voidAll}.
     */
    public void releaseAll(Batch batch, List<Line> lines, String notes) {
        batch.begin(lines);
        for (int i = 0; i < batch.lines.size(); i++) {
            releaseLine(batch, i, notes);
        }
    }

    /** Gives back one line. A missing inventory record is skipped; any other failure voids the whole attempt. */
    private void releaseLine(Batch batch, int lineIndex, String notes) {
        Line line = batch.lines.get(lineIndex);
        String operationId = batch.operationId(lineIndex);
        try {
            inventoryClient.releaseStock(line.productId(),
                    new StockChangeRequest(line.quantity(), PERFORMED_BY, notes, operationId));
            batch.confirmed++;
        } catch (FeignException e) {
            if (e.status() == 404) {
                log.warn("No inventory record for product {} any more; {} unit(s) not returned to stock",
                        line.productId(), line.quantity());
                return;
            }
            log.warn("Returning {} x product {} failed (status {}, operation {}); voiding all {} line(s) of {}",
                    line.quantity(), line.productId(), e.status(), operationId, batch.lines.size(), batch.key);
            voidAll(batch, notes + ": returning stock failed");
            throw DownstreamErrors.translate(e, INVENTORY, "Cannot return stock for product " + line.productId());
        } catch (RuntimeException e) {
            log.error("Returning {} x product {} failed unexpectedly (operation {}); voiding all {} line(s) of {}",
                    line.quantity(), line.productId(), operationId, batch.lines.size(), batch.key, e);
            voidAll(batch, notes + ": returning stock failed");
            throw new ServiceUnavailableException("Cannot return stock for product " + line.productId()
                    + ": " + INVENTORY + " is unavailable");
        }
    }

    /**
     * The undo: voids every operation of the attempt, last line first, whatever happened to the original
     * calls. Does nothing for an attempt that never called inventory-service or was voided already.
     * Never throws: a void that fails is logged at ERROR with its operationId and product, so that the stock
     * can be corrected by hand.
     */
    public void voidAll(Batch batch, String reason) {
        boolean nothingToVoid = batch == null || !batch.started || batch.voided;
        if (nothingToVoid) {
            return;
        }
        batch.voided = true;
        log.warn("Voiding the {} stock operation(s) of {} ({})", batch.lines.size(), batch.key, reason);
        for (int i = batch.lines.size() - 1; i >= 0; i--) {
            voidOperation(batch.operationId(i), batch.lines.get(i).productId(), reason);
        }
    }

    private void voidOperation(String operationId, Long productId, String reason) {
        try {
            VoidOperationResponse result = inventoryClient.voidOperation(
                    new VoidOperationRequest(operationId, productId));
            boolean wasApplied = result != null && Boolean.TRUE.equals(result.applied());
            String outcome = wasApplied ? "its stock change was undone" : "it had not been applied";
            log.info("Voided stock operation {} for product {} ({})", operationId, productId, outcome);
        } catch (RuntimeException e) {
            log.error("COMPENSATION FAILED: could not void stock operation {} for product {} ({}): {}. "
                    + "Manual stock correction needed.", operationId, productId, reason, e.getMessage());
        }
    }

    /** Picks the API error for a line whose reservation call failed. */
    private static ApiException reserveError(Line line, FeignException e) {
        if (e.status() == 404) {
            return new ConflictException("Product " + line.productId() + " has no inventory record");
        }
        String context;
        if (e.status() != 409) {
            context = "Cannot reserve stock for product " + line.productId();
        } else if (DownstreamErrors.detail(e) == null) {
            context = "Insufficient stock for product " + line.productId() + " (requested " + line.quantity() + ")";
        } else {
            // inventory says why: insufficient stock, or a lock wait that gave up ("please retry")
            context = "Cannot reserve " + line.quantity() + " x product " + line.productId();
        }
        return DownstreamErrors.translate(e, INVENTORY, context);
    }
}
