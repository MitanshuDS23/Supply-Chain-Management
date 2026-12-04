package com.example.springapp.service;

import com.example.common.web.ConflictException;
import com.example.common.web.Paging;
import com.example.common.web.ResourceNotFoundException;
import com.example.springapp.dto.SupplierCreateRequest;
import com.example.springapp.dto.SupplierUpdateRequest;
import com.example.springapp.models.Supplier;
import com.example.springapp.repositories.ProductRepository;
import com.example.springapp.repositories.SupplierRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.cache.annotation.CacheEvict;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

import static com.example.springapp.util.TextUtils.trimToNull;

/** Business logic for suppliers. */
@Service
@Slf4j
@RequiredArgsConstructor
public class SupplierService {

    static final String ID_PREFIX = "SUP-";
    private static final long FIRST_ID_NUMBER = 1001;

    private final SupplierRepository supplierRepository;
    private final ProductRepository productRepository;

    // Create, update and delete

    @Transactional
    public Supplier createSupplier(SupplierCreateRequest request) {
        String id = trimToNull(request.id());
        if (id == null) {
            id = nextSupplierId();
        } else if (supplierRepository.existsById(id)) {
            throw new ConflictException("Supplier with id " + id + " already exists");
        }
        Supplier supplier = Supplier.newSupplier(id);
        supplier.setName(request.name().trim());
        supplier.setContactPerson(trimToNull(request.contactPerson()));
        supplier.setEmail(trimToNull(request.email()));
        supplier.setPhone(trimToNull(request.phone()));
        supplier.setAddress(trimToNull(request.address()));
        supplier.setRating(request.rating());
        // A new supplier is always inserted, so two requests with the same id cannot overwrite each other (409).
        Supplier saved = supplierRepository.saveAndFlush(supplier);
        log.info("Created supplier {} '{}'", saved.getId(), saved.getName());
        return saved;
    }

    /** A new name is also copied to the supplier's products, so the whole product cache is cleared. */
    @Transactional
    @CacheEvict(cacheNames = ProductService.CACHE, allEntries = true)
    public Supplier updateSupplier(String id, SupplierUpdateRequest request) {
        Supplier supplier = findSupplier(id);
        if (request.name() != null) {
            String newName = request.name().trim();
            if (!newName.equals(supplier.getName())) {
                supplier.setName(newName);
                int renamedProducts = productRepository.updateSupplierName(id, newName);
                log.info("Supplier {} renamed; updated supplierName on {} product(s)", id, renamedProducts);
            }
        }
        if (request.contactPerson() != null) {
            supplier.setContactPerson(trimToNull(request.contactPerson()));
        }
        if (request.email() != null) {
            supplier.setEmail(trimToNull(request.email()));
        }
        if (request.phone() != null) {
            supplier.setPhone(trimToNull(request.phone()));
        }
        if (request.address() != null) {
            supplier.setAddress(trimToNull(request.address()));
        }
        if (request.rating() != null) {
            supplier.setRating(request.rating());
        }
        // saveAndFlush: a version conflict (409) is thrown here, not later at commit
        return supplierRepository.saveAndFlush(supplier);
    }

    @Transactional
    public Supplier updateSupplierRating(String id, double rating) {
        Supplier supplier = findSupplier(id);
        supplier.setRating(rating);
        // saveAndFlush, for the same reason as in updateSupplier
        return supplierRepository.saveAndFlush(supplier);
    }

    @Transactional
    public void deleteSupplier(String id) {
        // locked, so no product can be linked to the supplier while it is deleted
        Supplier supplier = supplierRepository.findByIdForUpdate(id).orElseThrow(() -> notFound(id));
        long productCount = productRepository.countBySupplierId(id);
        if (productCount > 0) {
            throw new ConflictException("Supplier " + id + " is referenced by " + productCount
                    + " product(s); reassign or delete them first");
        }
        supplierRepository.delete(supplier);
        log.info("Deleted supplier {}", id);
    }

    // Queries

    @Transactional(readOnly = true)
    public Supplier getSupplierById(String id) {
        return findSupplier(id);
    }

    @Transactional(readOnly = true)
    public List<Supplier> getAllSuppliers(int pageNo, int pageSize) {
        return supplierRepository.findAll(Paging.of(pageNo, pageSize, Sort.by("id"))).getContent();
    }

    @Transactional(readOnly = true)
    public List<Supplier> getTopRatedSuppliers(double minRating, int pageNo, int pageSize) {
        Sort bestFirst = Sort.by(Sort.Direction.DESC, "rating").and(Sort.by("id"));
        return supplierRepository.findByRatingGreaterThanEqual(minRating, Paging.of(pageNo, pageSize, bestFirst))
                .getContent();
    }

    // Helpers

    private Supplier findSupplier(String id) {
        return supplierRepository.findById(id).orElseThrow(() -> notFound(id));
    }

    private static ResourceNotFoundException notFound(String id) {
        return new ResourceNotFoundException("Supplier not found with id: " + id);
    }

    /** Next free id of the form SUP-1001, SUP-1002, ... */
    private String nextSupplierId() {
        long number = FIRST_ID_NUMBER + supplierRepository.count();
        String candidate = ID_PREFIX + number;
        while (supplierRepository.existsById(candidate)) {
            number++;
            candidate = ID_PREFIX + number;
        }
        return candidate;
    }
}
