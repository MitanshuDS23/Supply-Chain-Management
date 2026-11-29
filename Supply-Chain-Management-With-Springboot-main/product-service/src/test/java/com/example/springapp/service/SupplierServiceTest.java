package com.example.springapp.service;

import com.example.common.web.BadRequestException;
import com.example.common.web.ConflictException;
import com.example.common.web.ResourceNotFoundException;
import com.example.springapp.dto.SupplierCreateRequest;
import com.example.springapp.dto.SupplierUpdateRequest;
import com.example.springapp.models.Supplier;
import com.example.springapp.repositories.ProductRepository;
import com.example.springapp.repositories.SupplierRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;

import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class SupplierServiceTest {

    @Mock
    SupplierRepository supplierRepository;
    @Mock
    ProductRepository productRepository;

    SupplierService service;

    @BeforeEach
    void setUp() {
        service = new SupplierService(supplierRepository, productRepository);
    }

    private static Supplier stored(String id) {
        Supplier s = new Supplier();
        s.setId(id);
        s.setName("Acme");
        s.setEmail("sales@acme.test");
        s.setRating(4.0);
        return s;
    }

    @Test
    void deletingSupplierReferencedByProductsConflicts() {
        Supplier supplier = stored("SUP-1001");
        when(supplierRepository.findByIdForUpdate("SUP-1001")).thenReturn(Optional.of(supplier));
        when(productRepository.countBySupplierId("SUP-1001")).thenReturn(2L);

        assertThatThrownBy(() -> service.deleteSupplier("SUP-1001")).isInstanceOf(ConflictException.class);
        verify(supplierRepository, never()).delete(any());
    }

    @Test
    void deletingUnreferencedSupplierSucceeds() {
        Supplier supplier = stored("SUP-1001");
        when(supplierRepository.findByIdForUpdate("SUP-1001")).thenReturn(Optional.of(supplier));
        when(productRepository.countBySupplierId("SUP-1001")).thenReturn(0L);

        service.deleteSupplier("SUP-1001");

        verify(supplierRepository).delete(supplier);
    }

    @Test
    void deletingMissingSupplierIs404() {
        when(supplierRepository.findByIdForUpdate("SUP-9")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.deleteSupplier("SUP-9")).isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    void blankIdIsGeneratedAsNextFreeSupId() {
        when(supplierRepository.count()).thenReturn(2L);
        when(supplierRepository.existsById("SUP-1003")).thenReturn(true);
        when(supplierRepository.existsById("SUP-1004")).thenReturn(false);
        when(supplierRepository.saveAndFlush(any(Supplier.class))).thenAnswer(inv -> inv.getArgument(0));

        Supplier created = service.createSupplier(new SupplierCreateRequest(" ", "Globex", null, null, null, null, 3.5));

        assertThat(created.getId()).isEqualTo("SUP-1004");
        assertThat(created.isNew()).isTrue();
    }

    @Test
    void explicitDuplicateIdConflictsInsteadOfOverwriting() {
        when(supplierRepository.existsById("SUP-1001")).thenReturn(true);

        assertThatThrownBy(() -> service.createSupplier(
                new SupplierCreateRequest("SUP-1001", "Other", null, null, null, null, null)))
                .isInstanceOf(ConflictException.class);
        verify(supplierRepository, never()).saveAndFlush(any());
    }

    @Test
    void partialUpdateKeepsUntouchedFieldsAndPropagatesRename() {
        Supplier supplier = stored("SUP-1001");
        when(supplierRepository.findById("SUP-1001")).thenReturn(Optional.of(supplier));
        when(supplierRepository.saveAndFlush(supplier)).thenReturn(supplier);

        service.updateSupplier("SUP-1001", new SupplierUpdateRequest("Acme Foods", null, null, "555", null, null));

        assertThat(supplier.getName()).isEqualTo("Acme Foods");
        assertThat(supplier.getPhone()).isEqualTo("555");
        assertThat(supplier.getEmail()).isEqualTo("sales@acme.test");
        assertThat(supplier.getRating()).isEqualTo(4.0);
        verify(productRepository).updateSupplierName("SUP-1001", "Acme Foods");
    }

    @Test
    void updateWithoutRenameDoesNotTouchProducts() {
        Supplier supplier = stored("SUP-1001");
        when(supplierRepository.findById("SUP-1001")).thenReturn(Optional.of(supplier));
        when(supplierRepository.saveAndFlush(supplier)).thenReturn(supplier);

        service.updateSupplier("SUP-1001", new SupplierUpdateRequest(null, null, null, null, null, 2.0));

        assertThat(supplier.getRating()).isEqualTo(2.0);
        verify(productRepository, never()).updateSupplierName(anyString(), anyString());
    }

    @Test
    void ratingUpdateModifiesTheLoadedSupplier() {
        Supplier supplier = stored("SUP-1001");
        when(supplierRepository.findById("SUP-1001")).thenReturn(Optional.of(supplier));
        when(supplierRepository.saveAndFlush(supplier)).thenReturn(supplier);

        Supplier updated = service.updateSupplierRating("SUP-1001", 3.0);

        assertThat(updated).isSameAs(supplier);
        assertThat(supplier.getRating()).isEqualTo(3.0);
        assertThat(supplier.getName()).isEqualTo("Acme");
    }

    @Test
    void listsUseValidatedPaging() {
        when(supplierRepository.findAll(any(Pageable.class))).thenReturn(new PageImpl<>(List.of()));
        when(supplierRepository.findByRatingGreaterThanEqual(any(), any())).thenReturn(new PageImpl<>(List.of()));

        service.getAllSuppliers(1, 50);
        service.getTopRatedSuppliers(4.0, 0, 100);

        verify(supplierRepository).findAll(PageRequest.of(1, 50, Sort.by("id")));
        verify(supplierRepository).findByRatingGreaterThanEqual(4.0,
                PageRequest.of(0, 100, Sort.by(Sort.Direction.DESC, "rating").and(Sort.by("id"))));
    }

    @Test
    void outOfRangePagingIs400BeforeQuerying() {
        assertThatThrownBy(() -> service.getAllSuppliers(Integer.MAX_VALUE, 2)).isInstanceOf(BadRequestException.class);
        assertThatThrownBy(() -> service.getAllSuppliers(0, 0)).isInstanceOf(BadRequestException.class);
        assertThatThrownBy(() -> service.getTopRatedSuppliers(4.0, -1, 10)).isInstanceOf(BadRequestException.class);
        assertThatThrownBy(() -> service.getTopRatedSuppliers(4.0, 0, 501)).isInstanceOf(BadRequestException.class);
        verifyNoInteractions(supplierRepository);
    }
}
