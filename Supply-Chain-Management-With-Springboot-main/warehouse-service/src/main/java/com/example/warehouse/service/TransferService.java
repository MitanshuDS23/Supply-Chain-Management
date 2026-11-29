package com.example.warehouse.service;

import com.example.common.security.SecurityUtils;
import com.example.common.web.BadRequestException;
import com.example.common.web.ConflictException;
import com.example.common.web.ResourceNotFoundException;
import com.example.warehouse.domain.StockTransfer;
import com.example.warehouse.domain.TransferStatus;
import com.example.warehouse.domain.Warehouse;
import com.example.warehouse.dto.CreateTransferRequest;
import com.example.warehouse.dto.TransferResponse;
import com.example.warehouse.events.WarehouseEventPublisher;
import com.example.warehouse.events.WarehouseEventType;
import com.example.warehouse.repository.StockTransferRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Moving stock from one warehouse to another. A transfer goes through these steps:
 * <pre>
 * REQUESTED  --dispatch-->  IN_TRANSIT  --complete-->  COMPLETED
 * </pre>
 * Dispatch takes the units out of the source warehouse; complete adds them to the destination (its capacity
 * is checked). A transfer can be cancelled while REQUESTED (nothing to undo) or IN_TRANSIT (the units go back
 * to the source).
 */
@Service
@Slf4j
@RequiredArgsConstructor
public class TransferService {

    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("yyyyMMdd");

    private final StockTransferRepository transfers;
    private final StockLedger ledger;
    private final CatalogService catalog;
    private final WarehouseEventPublisher events;

    @Transactional
    public TransferResponse create(CreateTransferRequest request) {
        if (request.sourceWarehouseId().equals(request.destinationWarehouseId())) {
            throw new BadRequestException("Source and destination warehouse must be different");
        }
        Warehouse source = ledger.getWarehouse(request.sourceWarehouseId());
        Warehouse destination = ledger.getWarehouse(request.destinationWarehouseId());
        StockLedger.requireActive(source);
        StockLedger.requireActive(destination);

        // A product already stocked in the source keeps its name; otherwise product-service is asked.
        Optional<String> knownName = ledger.knownProductName(source.getId(), request.productId());
        String productName = knownName.isPresent()
                ? knownName.get()
                : catalog.requireProductName(request.productId());

        StockTransfer transfer = new StockTransfer();
        transfer.setSourceWarehouseId(source.getId());
        transfer.setDestinationWarehouseId(destination.getId());
        transfer.setProductId(request.productId());
        transfer.setProductName(productName);
        transfer.setQuantity(request.quantity());
        transfer.setStatus(TransferStatus.REQUESTED);
        transfer.setRequestedBy(SecurityUtils.currentUsername());
        transfer.setNotes(request.notes());
        // The real number needs the generated id, so a temporary one is saved first.
        transfer.setTransferNumber("TMP-" + UUID.randomUUID());
        StockTransfer saved = transfers.save(transfer);
        saved.setTransferNumber(transferNumber(saved.getCreatedAt(), saved.getId()));

        log.info("Transfer {} requested by {}: {} x product {} {} -> {}", saved.getTransferNumber(),
                saved.getRequestedBy(), saved.getQuantity(), saved.getProductId(), source.getCode(), destination.getCode());
        events.transfer(WarehouseEventType.TRANSFER_REQUESTED, saved, source,
                describe(saved, source, destination) + " requested by " + saved.getRequestedBy());
        return TransferResponse.from(saved);
    }

    @Transactional(readOnly = true)
    public List<TransferResponse> list(TransferStatus status) {
        List<StockTransfer> result;
        if (status == null) {
            result = transfers.findAllByOrderByCreatedAtDescIdDesc();
        } else {
            result = transfers.findByStatusOrderByCreatedAtDescIdDesc(status);
        }
        return result.stream().map(TransferResponse::from).toList();
    }

    @Transactional(readOnly = true)
    public TransferResponse get(Long id) {
        return TransferResponse.from(transfers.findById(id).orElseThrow(() -> notFound(id)));
    }

    /** Takes the quantity out of the source warehouse (409 if there is not enough) and marks the goods in transit. */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public TransferResponse dispatch(Long id) {
        StockTransfer transfer = lockOrThrow(id);
        requireTransition(transfer, TransferStatus.IN_TRANSIT, "dispatch");
        Warehouse source = ledger.getWarehouse(transfer.getSourceWarehouseId());
        Warehouse destination = ledger.getWarehouse(transfer.getDestinationWarehouseId());
        StockLedger.requireActive(source);
        StockLedger.requireActive(destination);
        ledger.remove(source.getId(), transfer.getProductId(), transfer.getQuantity());
        transfer.setStatus(TransferStatus.IN_TRANSIT);
        transfer.setDispatchedAt(Instant.now());
        StockTransfer saved = transfers.save(transfer);
        log.info("Transfer {} dispatched by {}", saved.getTransferNumber(), SecurityUtils.currentUsername());
        events.transfer(WarehouseEventType.TRANSFER_DISPATCHED, saved, source,
                describe(saved, source, destination) + " dispatched");
        return TransferResponse.from(saved);
    }

    /** Adds the goods to the destination warehouse (409 if it is inactive or would be over capacity). */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public TransferResponse complete(Long id) {
        StockTransfer transfer = lockOrThrow(id);
        requireTransition(transfer, TransferStatus.COMPLETED, "complete");
        Warehouse destination = ledger.lockWarehouse(transfer.getDestinationWarehouseId());
        StockLedger.Added added = ledger.add(destination, transfer.getProductId(), transfer.getProductName(),
                transfer.getQuantity(), null);
        transfer.setStatus(TransferStatus.COMPLETED);
        transfer.setCompletedAt(Instant.now());
        StockTransfer saved = transfers.save(transfer);
        log.info("Transfer {} completed into {} by {}", saved.getTransferNumber(), destination.getCode(),
                SecurityUtils.currentUsername());
        events.transfer(WarehouseEventType.TRANSFER_COMPLETED, saved, destination,
                "Transfer " + saved.getTransferNumber() + " of " + saved.getQuantity() + " x product "
                        + saved.getProductId() + " received in " + destination.getCode());
        ledger.warnIfNearCapacity(destination, added.usedAfter());
        return TransferResponse.from(saved);
    }

    /** REQUESTED: nothing to undo. IN_TRANSIT: the quantity goes back to the source warehouse. */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public TransferResponse cancel(Long id) {
        StockTransfer transfer = lockOrThrow(id);
        requireTransition(transfer, TransferStatus.CANCELLED, "cancel");
        TransferStatus previousStatus = transfer.getStatus();
        boolean wasInTransit = previousStatus == TransferStatus.IN_TRANSIT;

        Warehouse source;
        if (wasInTransit) {
            source = ledger.lockWarehouse(transfer.getSourceWarehouseId());
            ledger.add(source, transfer.getProductId(), transfer.getProductName(), transfer.getQuantity(), null);
        } else {
            source = ledger.getWarehouse(transfer.getSourceWarehouseId());
        }
        transfer.setStatus(TransferStatus.CANCELLED);
        StockTransfer saved = transfers.save(transfer);
        log.info("Transfer {} cancelled from {} by {}", saved.getTransferNumber(), previousStatus,
                SecurityUtils.currentUsername());

        String message = "Transfer " + saved.getTransferNumber() + " cancelled";
        if (wasInTransit) {
            message += "; " + saved.getQuantity() + " units returned to " + source.getCode();
        }
        events.transfer(WarehouseEventType.TRANSFER_CANCELLED, saved, source, message);
        return TransferResponse.from(saved);
    }

    /** For example TR-20261126-0007: the creation date and the id. */
    static String transferNumber(Instant createdAt, Long id) {
        LocalDate day = LocalDate.ofInstant(createdAt == null ? Instant.now() : createdAt, ZoneOffset.UTC);
        return "TR-" + DATE.format(day) + "-" + String.format("%04d", id);
    }

    /** Loads the transfer and locks its row, so two requests cannot change it at the same time. */
    private StockTransfer lockOrThrow(Long id) {
        return transfers.findByIdForUpdate(id).orElseThrow(() -> notFound(id));
    }

    private static ResourceNotFoundException notFound(Long id) {
        return new ResourceNotFoundException("Transfer not found: " + id);
    }

    private static void requireTransition(StockTransfer transfer, TransferStatus target, String action) {
        if (!transfer.getStatus().canTransitionTo(target)) {
            throw new ConflictException("Cannot " + action + " transfer " + transfer.getTransferNumber()
                    + " in status " + transfer.getStatus());
        }
    }

    private static String describe(StockTransfer transfer, Warehouse source, Warehouse destination) {
        return "Transfer " + transfer.getTransferNumber() + " of " + transfer.getQuantity() + " x product "
                + transfer.getProductId() + " from " + source.getCode() + " to " + destination.getCode();
    }
}
