package com.example.springapp.service;

import com.example.common.security.Roles;
import com.example.common.security.SecurityUtils;
import com.example.common.web.BadRequestException;
import com.example.common.web.ConflictException;
import com.example.common.web.Paging;
import com.example.common.web.ResourceNotFoundException;
import com.example.common.web.ServiceUnavailableException;
import com.example.springapp.client.ProductClient;
import com.example.springapp.dto.AdjustStockRequest;
import com.example.springapp.dto.CreateInventoryRequest;
import com.example.springapp.dto.ProductSummary;
import com.example.springapp.dto.StockChangeRequest;
import com.example.springapp.dto.VoidOperationResponse;
import com.example.springapp.events.InventoryEvent.EventType;
import com.example.springapp.events.InventoryEventPublisher;
import com.example.springapp.models.Inventory;
import com.example.springapp.models.StockOperation;
import com.example.springapp.models.StockOperation.Kind;
import com.example.springapp.models.StockTransaction;
import com.example.springapp.models.TransactionType;
import com.example.springapp.repositories.InventoryRepository;
import com.example.springapp.repositories.StockOperationRepository;
import com.example.springapp.repositories.StockTransactionRepository;
import feign.FeignException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * Business logic for stock levels. Every stock change does the same four things:
 * <ol>
 * <li>locks the product's stock row ({@code SELECT ... FOR UPDATE}), so two changes of the same product never
 * run at the same time;</li>
 * <li>checks the business rule (enough stock, enough capacity) and answers 409 if it is broken;</li>
 * <li>writes a {@link StockTransaction}, the ledger entry of the change;</li>
 * <li>publishes STOCK_UPDATED, plus LOW_STOCK_ALERT when the stock drops to the reorder level or below and
 * OUT_OF_STOCK when it reaches 0 (the events are sent after the commit).</li>
 * </ol>
 * Restock, reduce and release may carry an {@code operationId}. Such an operation is applied at most once (it is
 * stored in {@code stock_operations} in the same transaction) and can be undone by its id, see
 * {@link #voidOperation}.
 */
@Service
@Slf4j
public class InventoryService {

    static final int DEFAULT_REORDER_LEVEL = 10;
    static final int DEFAULT_MAX_CAPACITY = 100;
    static final String DEFAULT_LOCATION = "Main Warehouse";
    static final String PRODUCT_EVENTS_ACTOR = "product-events";
    static final String WRITE_OFF_NOTES = "Product deleted - stock written off";

    private final InventoryRepository inventoryRepository;
    private final StockTransactionRepository transactionRepository;
    private final StockOperationRepository operationRepository;
    private final InventoryEventPublisher eventPublisher;
    private final ProductClient productClient;
    /** Runs a piece of code in its own database transaction (used where a remote call must stay outside it). */
    private final TransactionTemplate transactionTemplate;

    /**
     * Result of restock / reduce / release: the stock record, and whether the call repeated an operationId that
     * had already been applied (then nothing changed).
     */
    public record StockChange(Inventory inventory, boolean replayed) {
    }

    public InventoryService(InventoryRepository inventoryRepository, StockTransactionRepository transactionRepository,
            StockOperationRepository operationRepository, InventoryEventPublisher eventPublisher,
            ProductClient productClient, PlatformTransactionManager transactionManager) {
        this.inventoryRepository = inventoryRepository;
        this.transactionRepository = transactionRepository;
        this.operationRepository = operationRepository;
        this.eventPublisher = eventPublisher;
        this.productClient = productClient;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
    }

    // ---------------------------------------------------------------- queries

    @Transactional(readOnly = true)
    public Inventory getInventoryByProductId(Long productId) {
        return inventoryRepository.findByProductId(productId).orElseThrow(() -> notFound(productId));
    }

    /** 400 for an invalid page/size (see {@link Paging}). */
    @Transactional(readOnly = true)
    public List<Inventory> getAllInventory(int pageNo, int pageSize) {
        return inventoryRepository.findAll(Paging.of(pageNo, pageSize, Sort.by("id"))).getContent();
    }

    @Transactional(readOnly = true)
    public List<Inventory> getLowStockItems() {
        return inventoryRepository.findLowStockItems();
    }

    /** Whether the product has a stock record (a product CREATED event then needs no product-service lookup). */
    @Transactional(readOnly = true)
    public boolean hasInventory(Long productId) {
        return inventoryRepository.existsByProductId(productId);
    }

    // ---------------------------------------------------------------- creation

    /**
     * POST /inventory: creates an empty stock record for an existing product. The product is looked up in
     * product-service before the database transaction starts, so no connection is held while waiting for it.
     */
    public Inventory createInventory(CreateInventoryRequest request) {
        Long productId = request.productId();
        if (inventoryRepository.existsByProductId(productId)) {
            throw alreadyExists(productId);
        }
        ProductSummary product = lookUpProduct(productId);
        String productName = product == null ? null : product.name();
        String location = textOrDefault(request.location(), DEFAULT_LOCATION);
        return transactionTemplate.execute(status -> saveNewInventory(productId, productName, 0,
                request.reorderLevel(), request.maxCapacity(), location, SecurityUtils.currentUsername()));
    }

    /**
     * Internal (product-service with a SERVICE token, or an ADMIN): creates the stock record with the product's
     * starting stock. The product must exist in product-service (404 if not, 503 if product-service is down), so
     * no record can be created for an unknown product. product-service calls this only after it has committed
     * the product. As in {@link #createInventory}, the lookup runs before the database transaction.
     */
    public Inventory createFromProduct(Long productId, String productName, int initialStock, Integer reorderLevel,
            Integer maxCapacity) {
        int level = reorderLevel == null ? DEFAULT_REORDER_LEVEL : reorderLevel;
        int capacity = maxCapacity == null ? defaultCapacity(initialStock) : maxCapacity;
        if (initialStock > capacity) {
            throw new BadRequestException("initialStock " + initialStock + " exceeds maxCapacity " + capacity);
        }
        if (inventoryRepository.existsByProductId(productId)) {
            throw alreadyExists(productId);
        }
        lookUpProduct(productId);
        return transactionTemplate.execute(status -> saveNewInventory(productId, productName, initialStock, level,
                capacity, DEFAULT_LOCATION, SecurityUtils.currentUsername()));
    }

    /**
     * product-events CREATED: creates a stock record with the default settings, unless the product already has
     * one (normally product-service has already created it directly, with the real starting stock).
     *
     * @return whether a record was created
     */
    @Transactional
    public boolean createDefaultIfMissing(Long productId, String productName) {
        return createDefaultIfMissing(productId, productName, null, null, null);
    }

    /**
     * product-events CREATED, when the direct creation by product-service did not happen: creates the stock
     * record, or does nothing if it already exists. {@code productName} and {@code initialStock} must be the
     * values product-service has stored for the product (ProductEventConsumer reads them again), never the
     * values of the event. The event's {@code reorderLevel} and {@code maxCapacity} are used only if
     * POST /inventory/create-from-product would accept them (reorder level not negative; capacity above 0 and
     * not below the starting stock). Otherwise the defaults are used, as for a missing value.
     *
     * @return whether a record was created
     */
    @Transactional
    public boolean createDefaultIfMissing(Long productId, String productName, Integer initialStock,
            Integer reorderLevel, Integer maxCapacity) {
        if (inventoryRepository.existsByProductId(productId)) {
            return false;
        }
        int stock = 0;
        if (initialStock != null && initialStock >= 0) {
            stock = initialStock;
        }
        int level = DEFAULT_REORDER_LEVEL;
        if (reorderLevel != null && reorderLevel >= 0) {
            level = reorderLevel;
        }
        int capacity = defaultCapacity(stock);
        boolean capacityIsValid = maxCapacity != null && maxCapacity > 0 && maxCapacity >= stock;
        if (capacityIsValid) {
            capacity = maxCapacity;
        }
        saveNewInventory(productId, productName, stock, level, capacity, DEFAULT_LOCATION, PRODUCT_EVENTS_ACTOR);
        return true;
    }

    /** Capacity when none is given: twice the starting stock, but at least 100 (and never above the int range). */
    static int defaultCapacity(int initialStock) {
        return (int) Math.min(Integer.MAX_VALUE, Math.max(DEFAULT_MAX_CAPACITY, 2L * initialStock));
    }

    /** Saves the new stock record with its first ledger entry (type INITIAL). */
    private Inventory saveNewInventory(Long productId, String productName, int initialStock, int reorderLevel,
            int maxCapacity, String location, String performedBy) {
        Inventory inventory = new Inventory();
        inventory.setProductId(productId);
        inventory.setProductName(productName);
        inventory.setCurrentStock(initialStock);
        inventory.setReorderLevel(reorderLevel);
        inventory.setMaxCapacity(maxCapacity);
        inventory.setLocation(location);
        inventory.setAverageDailyConsumption(0.0);
        inventory.setLastRestocked(LocalDateTime.now());
        // Flush now, so a second record for the same product fails here (unique product_id) and not at commit.
        Inventory saved = inventoryRepository.saveAndFlush(inventory);
        transactionRepository.save(StockTransaction.of(productId, TransactionType.INITIAL, 0, initialStock,
                performedBy, "Inventory record created"));
        if (initialStock != 0) {
            eventPublisher.publish(EventType.STOCK_UPDATED, saved, initialStock, TransactionType.INITIAL);
        }
        log.info("Created inventory for product {} (stock {}, reorder level {}, capacity {})", productId,
                initialStock, reorderLevel, maxCapacity);
        return saved;
    }

    // ---------------------------------------------------------------- stock changes

    /** Goods received. 409 if the stock would go above maxCapacity. */
    @Transactional
    public StockChange restock(Long productId, StockChangeRequest request) {
        Inventory inventory = lockInventory(productId);
        int quantity = request.quantity();
        if (isReplay(inventory, request.operationId(), Kind.RESTOCK, quantity, TransactionType.RESTOCK)) {
            return new StockChange(inventory, true);
        }
        long newStock = (long) inventory.getCurrentStock() + quantity;
        if (newStock > inventory.getMaxCapacity()) {
            throw new ConflictException("Restocking " + quantity + " units would exceed the maximum capacity of "
                    + inventory.getMaxCapacity() + " (current stock " + inventory.getCurrentStock() + ")");
        }
        inventory.setLastRestocked(LocalDateTime.now());
        changeStock(inventory, (int) newStock, TransactionType.RESTOCK, performer(request.performedBy()),
                textOrDefault(request.notes(), "Product restocked"));
        recordOperation(request.operationId(), productId, Kind.RESTOCK, quantity, TransactionType.RESTOCK);
        return new StockChange(inventory, false);
    }

    /** Stock taken out for a sale or an order reservation. 409 if there is not enough stock. */
    @Transactional
    public StockChange reduceStock(Long productId, StockChangeRequest request) {
        Inventory inventory = lockInventory(productId);
        int quantity = request.quantity();
        TransactionType type = reduceType(request.transactionType());
        if (isReplay(inventory, request.operationId(), Kind.REDUCE, quantity, type)) {
            return new StockChange(inventory, true);
        }
        if (inventory.getCurrentStock() < quantity) {
            throw new ConflictException("Insufficient stock for product " + productId + ": requested " + quantity
                    + ", available " + inventory.getCurrentStock());
        }
        String defaultNotes;
        if (type == TransactionType.SALE) {
            defaultNotes = "Stock reduced for sale";
        } else {
            defaultNotes = "Stock reduced (" + type + ")";
        }
        changeStock(inventory, inventory.getCurrentStock() - quantity, type, performer(request.performedBy()),
                textOrDefault(request.notes(), defaultNotes));
        recordOperation(request.operationId(), productId, Kind.REDUCE, quantity, type);
        return new StockChange(inventory, false);
    }

    /** Stock given back by a cancelled order. No capacity check: these units were ours a moment ago. */
    @Transactional
    public StockChange releaseStock(Long productId, StockChangeRequest request) {
        Inventory inventory = lockInventory(productId);
        int quantity = request.quantity();
        if (isReplay(inventory, request.operationId(), Kind.RELEASE, quantity, TransactionType.RETURNED)) {
            return new StockChange(inventory, true);
        }
        long newStock = (long) inventory.getCurrentStock() + quantity;
        if (newStock > Integer.MAX_VALUE) {
            throw new ConflictException("Releasing " + quantity + " units overflows the stock counter");
        }
        changeStock(inventory, (int) newStock, TransactionType.RETURNED, performer(request.performedBy()),
                textOrDefault(request.notes(), "Stock released"));
        recordOperation(request.operationId(), productId, Kind.RELEASE, quantity, TransactionType.RETURNED);
        return new StockChange(inventory, false);
    }

    /**
     * POST /inventory/operations/void: undoes the stock operation {@code operationId} of product
     * {@code productId}. Calling it again changes nothing, and it is safe even if the original call never arrived:
     * <ul>
     * <li>the operation is APPLIED: the opposite stock change is made (without a capacity check) and written to
     * the ledger with the notes "Voided operation &lt;id&gt;"; the operation becomes VOIDED. 409 if a release or
     * restock cannot be taken back because its units have been used since.</li>
     * <li>the id is unknown: a VOIDED marker (a "tombstone") is stored, so the original call is refused with 409
     * if it arrives late. This also happens when the product has no stock record.</li>
     * <li>the operation is already VOIDED: nothing changes.</li>
     * </ul>
     * 409 when the operation belongs to another product, or when the product of an applied operation has no stock
     * record any more (the product was deleted and its stock written off).
     *
     * <p>Not {@code @Transactional} on purpose: the second attempt below needs a new transaction of its own.
     */
    public VoidOperationResponse voidOperation(String operationId, Long productId) {
        try {
            return transactionTemplate.execute(status -> voidInTransaction(operationId, productId));
        } catch (DataIntegrityViolationException e) {
            // Two voids of the same unknown id stored the tombstone at the same time. That is only possible when
            // the product has no stock row to lock. The other void won, so read its result in a new transaction.
            log.info("Stock operation {} was recorded concurrently; re-reading it", operationId);
            return transactionTemplate.execute(status -> voidInTransaction(operationId, productId));
        }
    }

    private VoidOperationResponse voidInTransaction(String operationId, Long productId) {
        // Lock the stock row first: the operation is then read after any other change of this product has committed.
        Optional<Inventory> lockedInventory = inventoryRepository.findByProductIdForUpdate(productId);
        Optional<StockOperation> existing = operationRepository.findByOperationId(operationId);

        if (existing.isEmpty()) {
            operationRepository.saveAndFlush(StockOperation.tombstone(operationId, productId));
            log.info("Stock operation {} of product {} voided before it was applied; it will be refused if it arrives",
                    operationId, productId);
            return VoidOperationResponse.nothingToReverse(operationId);
        }

        StockOperation operation = existing.get();
        requireSameProduct(operation, productId);
        if (operation.isVoided()) {
            log.info("Stock operation {} of product {} was already voided", operationId, productId);
            return VoidOperationResponse.nothingToReverse(operationId);
        }

        Inventory inventory = lockedInventory.orElseThrow(() -> new ConflictException("Cannot void " + operationId
                + ": product " + productId + " no longer has an inventory record"));
        int newStock = stockAfterVoid(operationId, operation, inventory);
        TransactionType reversalType = inverseLedgerType(operation);
        changeStock(inventory, newStock, reversalType, SecurityUtils.currentUsername(),
                "Voided operation " + operationId);
        operation.markVoided();
        log.info("Voided stock operation {} ({} of {} x{}, recorded {}): stock now {}", operationId,
                operation.getKind(), productId, operation.getQuantity(), reversalType, newStock);
        return VoidOperationResponse.reversed(operationId, inventory);
    }

    /**
     * The stock after undoing the operation: a reduce gets its units back, a release or restock loses them again.
     * No capacity check (this only corrects an earlier change). 409 if the units have been used since, or if the
     * stock counter would overflow.
     */
    private static int stockAfterVoid(String operationId, StockOperation operation, Inventory inventory) {
        int quantity = operation.getQuantity();
        long newStock;
        if (operation.getKind() == Kind.REDUCE) {
            newStock = (long) inventory.getCurrentStock() + quantity;
        } else {
            newStock = (long) inventory.getCurrentStock() - quantity;
        }
        if (newStock < 0) {
            throw new ConflictException("Cannot void " + operationId + ": stock already consumed");
        }
        if (newStock > Integer.MAX_VALUE) {
            throw new ConflictException("Cannot void " + operationId + ": the stock counter would overflow");
        }
        return (int) newStock;
    }

    /**
     * The ledger type used for the entry that undoes an applied operation. It is chosen so that the operation and
     * its undo cancel each other out in the sales rate, which counts only SALE and RETURNED entries:
     * a reduce recorded as SALE is undone as RETURNED, and a release (recorded as RETURNED) is undone as SALE.
     * Everything else (a reduce recorded as ADJUSTMENT or DAMAGED, and a restock) is undone as ADJUSTMENT,
     * because neither side counts in the sales rate.
     */
    static TransactionType inverseLedgerType(StockOperation operation) {
        boolean recordedAsSale = operation.getLedgerType() == TransactionType.SALE;
        return switch (operation.getKind()) {
            case REDUCE -> recordedAsSale ? TransactionType.RETURNED : TransactionType.ADJUSTMENT;
            case RELEASE -> TransactionType.SALE;
            case RESTOCK -> TransactionType.ADJUSTMENT;
        };
    }

    /**
     * Sets the stock to a value that was counted by hand. Not limited by maxCapacity: the count is the truth,
     * and refusing it would leave the books wrong.
     */
    @Transactional
    public Inventory adjustStock(Long productId, AdjustStockRequest request) {
        Inventory inventory = lockInventory(productId);
        changeStock(inventory, request.newStock(), TransactionType.ADJUSTMENT, SecurityUtils.currentUsername(),
                request.reason().trim());
        return inventory;
    }

    /** Raising the reorder level above the current stock also makes the stock "low": LOW_STOCK_ALERT is sent. */
    @Transactional
    public Inventory updateReorderLevel(Long productId, int reorderLevel) {
        Inventory inventory = lockInventory(productId);
        boolean wasLow = inventory.isLowStock();
        inventory.setReorderLevel(reorderLevel);
        if (!wasLow && inventory.isLowStock()) {
            eventPublisher.publish(EventType.LOW_STOCK_ALERT, inventory, 0, null);
        }
        return inventory;
    }

    @Transactional
    public Inventory updateAverageDailyConsumption(Long productId, double averageDailyConsumption) {
        Inventory inventory = lockInventory(productId);
        inventory.setAverageDailyConsumption(averageDailyConsumption);
        return inventory;
    }

    // ---------------------------------------------------------------- product-events

    /**
     * product-events UPDATED: copies the product's new name to the stock record (does nothing if there is no
     * record). {@code productName} must be the name product-service has stored, never the name in the event.
     */
    @Transactional
    public void syncProductName(Long productId, String productName) {
        Optional<Inventory> found = inventoryRepository.findByProductIdForUpdate(productId);
        if (found.isEmpty()) {
            log.info("No inventory record for updated product {}; nothing to sync", productId);
            return;
        }
        Inventory inventory = found.get();
        boolean nameChanged = productName != null && !productName.equals(inventory.getProductName());
        if (nameChanged) {
            inventory.setProductName(productName);
            log.info("Product {} renamed to '{}'", productId, productName);
        }
    }

    /**
     * product-events DELETED: removes the stock record; the ledger (transaction history) is kept. Stock that is
     * still on hand is first written off with an ADJUSTMENT entry (new stock 0), so the ledger accounts for it.
     * No stock events are published for a product that no longer exists.
     *
     * @return whether there was a record to delete
     */
    @Transactional
    public boolean deleteForProduct(Long productId) {
        Optional<Inventory> found = inventoryRepository.findByProductIdForUpdate(productId);
        if (found.isEmpty()) {
            return false;
        }
        Inventory inventory = found.get();
        int stock = inventory.getCurrentStock();
        if (stock != 0) {
            transactionRepository.save(StockTransaction.of(productId, TransactionType.ADJUSTMENT, stock, 0,
                    PRODUCT_EVENTS_ACTOR, WRITE_OFF_NOTES));
        }
        inventoryRepository.delete(inventory);
        log.info("Deleted inventory of removed product {} ({} units written off)", productId, stock);
        return true;
    }

    // ---------------------------------------------------------------- helpers

    /** Reads the stock row with {@code SELECT ... FOR UPDATE}; it stays locked until the transaction ends. */
    private Inventory lockInventory(Long productId) {
        return inventoryRepository.findByProductIdForUpdate(productId).orElseThrow(() -> notFound(productId));
    }

    /** The ledger type of a reduce: SALE unless the request names another type (ADJUSTMENT or DAMAGED). */
    private static TransactionType reduceType(String requestedType) {
        if (requestedType == null || requestedType.isBlank()) {
            return TransactionType.SALE;
        }
        return TransactionType.valueOf(requestedType.trim().toUpperCase(Locale.ROOT));
    }

    /**
     * Checks, under the row lock, whether this operationId was applied before. False when the request has no
     * operationId or the id is new (make the change now); true when exactly this change was already made (a
     * repeated call: change nothing). 409 if the id was voided, belongs to another product or was used for a
     * different change.
     */
    private boolean isReplay(Inventory inventory, String operationId, Kind kind, int quantity,
            TransactionType ledgerType) {
        if (operationId == null) {
            return false;
        }
        Optional<StockOperation> existing = operationRepository.findByOperationId(operationId);
        if (existing.isEmpty()) {
            return false;
        }
        StockOperation operation = existing.get();
        requireSameProduct(operation, inventory.getProductId());
        if (operation.isVoided()) {
            throw new ConflictException("Stock operation " + operationId + " was voided");
        }
        boolean sameChange = operation.getKind() == kind && operation.getQuantity() == quantity
                && operation.getLedgerType() == ledgerType;
        if (!sameChange) {
            throw new ConflictException("Stock operation " + operationId + " was already applied as a different change ("
                    + operation.getKind() + " of " + operation.getQuantity() + ", " + operation.getLedgerType() + ")");
        }
        log.info("Stock operation {} of product {} was already applied; the repeated call changes nothing",
                operationId, inventory.getProductId());
        return true;
    }

    /** Stores the operationId in the transaction of the stock change, so both are saved together or not at all. */
    private void recordOperation(String operationId, Long productId, Kind kind, int quantity,
            TransactionType ledgerType) {
        if (operationId != null) {
            operationRepository.saveAndFlush(StockOperation.applied(operationId, productId, kind, quantity, ledgerType));
        }
    }

    private static void requireSameProduct(StockOperation operation, Long productId) {
        if (!operation.getProductId().equals(productId)) {
            throw new ConflictException("Stock operation " + operation.getOperationId() + " belongs to product "
                    + operation.getProductId() + ", not " + productId);
        }
    }

    /** Sets the new stock on the locked row, writes the ledger entry and publishes the events. */
    private void changeStock(Inventory inventory, int newStock, TransactionType type, String performedBy,
            String notes) {
        int previousStock = inventory.getCurrentStock();
        inventory.setCurrentStock(newStock);
        transactionRepository.save(StockTransaction.of(inventory.getProductId(), type, previousStock, newStock,
                performedBy, notes));
        publishStockEvents(inventory, previousStock, newStock, type);
        log.debug("{} product {}: {} -> {}", type, inventory.getProductId(), previousStock, newStock);
    }

    /**
     * STOCK_UPDATED for every real change, LOW_STOCK_ALERT when the stock was above the reorder level and is not
     * any more, OUT_OF_STOCK when the last units are gone.
     */
    private void publishStockEvents(Inventory inventory, int previousStock, int newStock, TransactionType type) {
        int change = newStock - previousStock;
        if (change == 0) {
            return;
        }
        eventPublisher.publish(EventType.STOCK_UPDATED, inventory, change, type);

        int reorderLevel = inventory.getReorderLevel();
        boolean wasLow = Inventory.isLow(previousStock, reorderLevel);
        boolean isLowNow = Inventory.isLow(newStock, reorderLevel);
        if (!wasLow && isLowNow) {
            eventPublisher.publish(EventType.LOW_STOCK_ALERT, inventory, change, type);
        }
        boolean ranOut = previousStock > 0 && newStock == 0;
        if (ranOut) {
            eventPublisher.publish(EventType.OUT_OF_STOCK, inventory, change, type);
        }
    }

    /** Asks product-service for the product: 404 if it does not exist, 503 if product-service is unavailable. */
    private ProductSummary lookUpProduct(Long productId) {
        try {
            return productClient.getProductById(productId);
        } catch (FeignException.NotFound e) {
            throw new ResourceNotFoundException("Product not found with id: " + productId);
        } catch (FeignException e) {
            boolean clientError = e.status() >= 400 && e.status() < 500;
            if (clientError) {
                throw e; // 401/403 from product-service: passed on unchanged by the global handler
            }
            log.warn("product-service unavailable while creating inventory for product {}: {}", productId,
                    e.getMessage());
            throw new ServiceUnavailableException("product-service is unavailable, try again later");
        }
    }

    /**
     * The name written to the ledger as "performed by". Normally the caller's own username. Only a SERVICE caller
     * (for example order-service) may name the user or document it acts for, which is recorded as
     * "name (via service)". A SERVICE caller that names itself is recorded once.
     */
    private static String performer(String requestedName) {
        String caller = SecurityUtils.currentUsername();
        boolean nameGiven = requestedName != null && !requestedName.isBlank();
        if (!nameGiven || !SecurityUtils.hasRole(Roles.SERVICE)) {
            return caller;
        }
        String name = requestedName.trim();
        if (name.equalsIgnoreCase(caller)) {
            return caller;
        }
        return name + " (via " + caller + ")";
    }

    /** The trimmed text, or the default when the text is missing or blank. */
    private static String textOrDefault(String text, String defaultText) {
        if (text == null || text.isBlank()) {
            return defaultText;
        }
        return text.trim();
    }

    private static ResourceNotFoundException notFound(Long productId) {
        return new ResourceNotFoundException("Inventory not found for product: " + productId);
    }

    private static ConflictException alreadyExists(Long productId) {
        return new ConflictException("Inventory already exists for product: " + productId);
    }
}
