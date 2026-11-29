package com.example.springapp.service;

import com.example.common.web.BadRequestException;
import com.example.common.web.ConflictException;
import com.example.common.web.Paging;
import com.example.common.web.ResourceNotFoundException;
import com.example.common.web.ServiceUnavailableException;
import com.example.springapp.client.InventoryClient;
import com.example.springapp.client.ProcurementClient;
import com.example.springapp.client.ProcurementClient.OpenPurchaseOrderCount;
import com.example.springapp.dto.ProductCreateRequest;
import com.example.springapp.dto.ProductUpdateRequest;
import com.example.springapp.events.ProductEvent.EventType;
import com.example.springapp.events.ProductEventPublisher;
import com.example.springapp.models.Product;
import com.example.springapp.models.Supplier;
import com.example.springapp.repositories.ProductRepository;
import com.example.springapp.repositories.SupplierRepository;
import feign.FeignException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.cache.annotation.CacheEvict;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;

import static com.example.springapp.util.TextUtils.trimToNull;

/** Business logic for products: create, update, delete and the read queries. */
@Service
@Slf4j
public class ProductService {

    public static final String CACHE = "products";
    static final int DEFAULT_REORDER_LEVEL = 10;
    static final int MIN_DEFAULT_CAPACITY = 100;
    static final String QUANTITY_NOT_UPDATABLE = "quantity is managed by inventory-service (use /inventory endpoints)";

    private final ProductRepository productRepository;
    private final SupplierRepository supplierRepository;
    private final InventoryClient inventoryClient;
    private final ProcurementClient procurementClient;
    private final ProductEventPublisher eventPublisher;
    /** Runs a piece of code in its own database transaction (used where a remote call must stay outside it). */
    private final TransactionTemplate transactionTemplate;

    public ProductService(ProductRepository productRepository, SupplierRepository supplierRepository,
            InventoryClient inventoryClient, ProcurementClient procurementClient,
            ProductEventPublisher eventPublisher, PlatformTransactionManager transactionManager) {
        this.productRepository = productRepository;
        this.supplierRepository = supplierRepository;
        this.inventoryClient = inventoryClient;
        this.procurementClient = procurementClient;
        this.eventPublisher = eventPublisher;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
    }

    // ---------------------------------------------------------------- create / update / delete

    /**
     * Saves the product first (in its own transaction), then creates its stock record in inventory-service.
     * If inventory-service is down the product is still kept: inventory-service creates the stock record later
     * from the CREATED event. {@code quantity} is the starting stock; after that stock only changes in
     * inventory-service.
     */
    public Product createProduct(ProductCreateRequest request) {
        int initialStock = request.quantity() == null ? 0 : request.quantity();
        int reorderLevel = request.reorderLevel() == null ? DEFAULT_REORDER_LEVEL : request.reorderLevel();
        int maxCapacity = request.maxCapacity() == null ? defaultCapacity(initialStock) : request.maxCapacity();
        if (initialStock > maxCapacity) {
            throw new BadRequestException("Initial quantity " + initialStock + " exceeds maxCapacity " + maxCapacity);
        }

        Product saved = transactionTemplate.execute(status -> saveNewProduct(request, initialStock));

        // The product is committed now. Call inventory-service first and publish the event after it.
        createInventoryRecord(saved, initialStock, reorderLevel, maxCapacity);
        eventPublisher.publishCreated(saved, initialStock, reorderLevel, maxCapacity);
        log.info("Created product {} '{}'", saved.getId(), saved.getName());
        return saved;
    }

    private Product saveNewProduct(ProductCreateRequest request, int initialStock) {
        Product product = new Product();
        product.setName(request.name().trim());
        product.setPrice(request.price());
        product.setCategory(trimToNull(request.category()));
        product.setDescription(trimToNull(request.description()));
        product.setQuantity(initialStock);
        assignBarcode(product, trimToNull(request.barcode()));
        assignSupplier(product, trimToNull(request.supplierId()));
        return productRepository.save(product);
    }

    /**
     * Changes only the fields that are present in the request. Stock cannot be changed here.
     * If two people update the same product at once, the second one gets a 409 (version check).
     */
    @Transactional
    @CacheEvict(cacheNames = CACHE, key = "#id")
    public Product updateProduct(Long id, ProductUpdateRequest request) {
        if (request.quantity() != null) {
            throw new BadRequestException(QUANTITY_NOT_UPDATABLE);
        }
        Product product = findProduct(id);
        if (request.name() != null) {
            product.setName(request.name().trim());
        }
        if (request.price() != null) {
            product.setPrice(request.price());
        }
        if (request.category() != null) {
            product.setCategory(trimToNull(request.category()));
        }
        if (request.description() != null) {
            product.setDescription(trimToNull(request.description()));
        }
        if (request.barcode() != null) {
            assignBarcode(product, trimToNull(request.barcode()));
        }
        if (request.supplierId() != null) {
            assignSupplier(product, trimToNull(request.supplierId()));
        }
        Product saved = productRepository.saveAndFlush(product);
        eventPublisher.publish(EventType.UPDATED, saved);
        log.info("Updated product {}", id);
        return saved;
    }

    /**
     * Deletes the product, unless an open purchase order still contains it (409).
     * procurement-service is asked before the delete transaction starts; if it does not answer, the delete is
     * refused with 503. The DELETED event tells inventory-service to remove the stock record.
     */
    @CacheEvict(cacheNames = CACHE, key = "#id")
    public void deleteProduct(Long id) {
        if (!productRepository.existsById(id)) {
            throw notFound(id);
        }
        long openPurchaseOrders = countOpenPurchaseOrders(id);
        if (openPurchaseOrders > 0) {
            throw new ConflictException("Product " + id + " is on " + openPurchaseOrders + " open purchase order(s)");
        }
        transactionTemplate.executeWithoutResult(status -> {
            Product product = findProduct(id);
            productRepository.delete(product);
            eventPublisher.publish(EventType.DELETED, product);
        });
        log.info("Deleted product {}", id);
    }

    // ---------------------------------------------------------------- queries

    @Transactional(readOnly = true)
    @Cacheable(cacheNames = CACHE, key = "#id")
    public Product getProductById(Long id) {
        return findProduct(id);
    }

    @Transactional(readOnly = true)
    public Page<Product> getAllProducts(int pageNo, int pageSize) {
        return productRepository.findAll(Paging.of(pageNo, pageSize, Sort.by("id")));
    }

    @Transactional(readOnly = true)
    public List<Product> getProductsByCategory(String category, int pageNo, int pageSize) {
        return productRepository.findByCategoryIgnoreCase(category, Paging.of(pageNo, pageSize, Sort.by("name")))
                .getContent();
    }

    @Transactional(readOnly = true)
    public List<Product> getProductsBySupplier(String supplierId, int pageNo, int pageSize) {
        return productRepository.findBySupplierId(supplierId, Paging.of(pageNo, pageSize, Sort.by("name")))
                .getContent();
    }

    @Transactional(readOnly = true)
    public List<Product> searchProducts(String keyword, int pageNo, int pageSize) {
        return productRepository.findByNameContainingIgnoreCase(keyword.trim(),
                Paging.of(pageNo, pageSize, Sort.by("name"))).getContent();
    }

    // ---------------------------------------------------------------- helpers

    private Product findProduct(Long id) {
        return productRepository.findById(id).orElseThrow(() -> notFound(id));
    }

    private static ResourceNotFoundException notFound(Long id) {
        return new ResourceNotFoundException("Product not found with id: " + id);
    }

    /** Asks procurement-service how many open purchase orders contain the product. Any failure is a 503. */
    private long countOpenPurchaseOrders(Long productId) {
        OpenPurchaseOrderCount response;
        try {
            response = procurementClient.countOpenPurchaseOrders(productId);
        } catch (RuntimeException e) {
            int status = e instanceof FeignException feignError ? feignError.status() : -1;
            log.warn("Open purchase order check for product {} failed (status {}): {}", productId, status,
                    e.getMessage());
            throw procurementUnavailable(productId);
        }
        boolean invalidAnswer = response == null || response.openPurchaseOrders() == null
                || response.openPurchaseOrders() < 0;
        if (invalidAnswer) {
            log.warn("procurement-service returned an invalid open purchase order count for product {}: {}",
                    productId, response);
            throw procurementUnavailable(productId);
        }
        return response.openPurchaseOrders();
    }

    private static ServiceUnavailableException procurementUnavailable(Long productId) {
        return new ServiceUnavailableException("Cannot delete product " + productId
                + ": procurement-service could not confirm that it is on no open purchase order; try again later");
    }

    /** Sets the barcode. A barcode that another product already uses is a 409. */
    private void assignBarcode(Product product, String barcode) {
        boolean barcodeChanged = barcode != null && !barcode.equals(product.getBarcode());
        if (barcodeChanged) {
            boolean isNewProduct = product.getId() == null;
            boolean taken = isNewProduct
                    ? productRepository.existsByBarcode(barcode)
                    : productRepository.existsByBarcodeAndIdNot(barcode, product.getId());
            if (taken) {
                throw new ConflictException("Product with barcode " + barcode + " already exists");
            }
        }
        product.setBarcode(barcode);
    }

    /** Links the product to the supplier and copies the supplier's name. An unknown supplier is a 400. */
    private void assignSupplier(Product product, String supplierId) {
        if (supplierId == null) {
            product.setSupplierId(null);
            product.setSupplierName(null);
            return;
        }
        // The supplier row is locked for reading, so it cannot be deleted while we link to it.
        Supplier supplier = supplierRepository.findByIdForShare(supplierId)
                .orElseThrow(() -> new BadRequestException("Supplier " + supplierId + " does not exist"));
        product.setSupplierId(supplier.getId());
        product.setSupplierName(supplier.getName());
    }

    /** Creates the stock record in inventory-service. A failure is only logged: the product stays. */
    private void createInventoryRecord(Product product, int initialStock, int reorderLevel, int maxCapacity) {
        try {
            inventoryClient.createInventoryFromProduct(product.getId(), product.getName(), initialStock,
                    reorderLevel, maxCapacity);
            log.info("Inventory record created for product {} (initialStock={}, reorderLevel={}, maxCapacity={})",
                    product.getId(), initialStock, reorderLevel, maxCapacity);
        } catch (FeignException.Conflict e) {
            log.info("Inventory record for product {} already exists", product.getId());
        } catch (RuntimeException e) {
            log.warn("Could not create inventory for product {} ({}); inventory-service will create a default "
                    + "record from the CREATED event", product.getId(), e.getMessage());
        }
    }

    /** Capacity when the request gives none: twice the starting stock, but at least 100. */
    static int defaultCapacity(int initialStock) {
        return (int) Math.min(Integer.MAX_VALUE, Math.max(MIN_DEFAULT_CAPACITY, 2L * initialStock));
    }
}
