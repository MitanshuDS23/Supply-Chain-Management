package com.example.springapp.controllers;

import com.example.common.security.Authz;
import com.example.springapp.dto.MessageResponse;
import com.example.springapp.dto.RatingRequest;
import com.example.springapp.dto.SupplierCreateRequest;
import com.example.springapp.dto.SupplierResponse;
import com.example.springapp.dto.SupplierUpdateRequest;
import com.example.springapp.models.Supplier;
import com.example.springapp.service.SupplierService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/** REST endpoints for suppliers (reached through the gateway as /api/suppliers). */
@RestController
@RequestMapping("/suppliers")
@RequiredArgsConstructor
public class SupplierController {

    private final SupplierService supplierService;

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize(Authz.CATALOG_WRITE)
    public SupplierResponse addSupplier(@Valid @RequestBody SupplierCreateRequest request) {
        Supplier supplier = supplierService.createSupplier(request);
        return new SupplierResponse("Supplier added successfully with ID: " + supplier.getId(), supplier);
    }

    @GetMapping
    @PreAuthorize(Authz.AUTHENTICATED)
    public List<Supplier> getAllSuppliers(@RequestParam(defaultValue = "0") int pageNo,
            @RequestParam(defaultValue = "10") int pageSize) {
        return supplierService.getAllSuppliers(pageNo, pageSize);
    }

    @GetMapping("/top-rated")
    @PreAuthorize(Authz.AUTHENTICATED)
    public List<Supplier> getTopRatedSuppliers(@RequestParam(defaultValue = "4.0") double minRating,
            @RequestParam(defaultValue = "0") int pageNo, @RequestParam(defaultValue = "100") int pageSize) {
        return supplierService.getTopRatedSuppliers(minRating, pageNo, pageSize);
    }

    @GetMapping("/{id}")
    @PreAuthorize(Authz.AUTHENTICATED)
    public Supplier getSupplierById(@PathVariable String id) {
        return supplierService.getSupplierById(id);
    }

    @PutMapping("/{id}")
    @PreAuthorize(Authz.CATALOG_WRITE)
    public SupplierResponse updateSupplier(@PathVariable String id, @Valid @RequestBody SupplierUpdateRequest request) {
        return new SupplierResponse("Supplier updated successfully", supplierService.updateSupplier(id, request));
    }

    @DeleteMapping("/{id}")
    @PreAuthorize(Authz.CATALOG_WRITE)
    public MessageResponse deleteSupplier(@PathVariable String id) {
        supplierService.deleteSupplier(id);
        return new MessageResponse("Supplier deleted successfully");
    }

    @PutMapping("/{id}/rating")
    @PreAuthorize(Authz.CATALOG_WRITE)
    public SupplierResponse updateRating(@PathVariable String id, @Valid @RequestBody RatingRequest request) {
        Supplier supplier = supplierService.updateSupplierRating(id, request.rating());
        return new SupplierResponse("Supplier rating updated to: " + supplier.getRating(), supplier);
    }
}
