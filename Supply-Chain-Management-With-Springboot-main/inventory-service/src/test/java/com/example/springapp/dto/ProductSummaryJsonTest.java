package com.example.springapp.dto;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** ProductSummary reads product-service's GET /products/{id} JSON, whatever other fields it carries. */
class ProductSummaryJsonTest {

    /** Strict about unknown fields, so the record's own annotation is what makes the extra fields harmless. */
    private final ObjectMapper mapper = new ObjectMapper()
            .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES);

    @Test
    void readsNameAndInitialQuantityFromTheProductJson() throws Exception {
        ProductSummary product = mapper.readValue("""
                { "id": 7, "name": "Milk", "category": "Dairy", "description": null, "price": 2.50,
                  "barcode": null, "supplierId": "SUP-1001", "supplierName": "Acme Dairy", "quantity": 40,
                  "version": 3, "createdDate": "2026-11-16T09:00:00", "updatedDate": "2026-11-16T10:00:00" }""",
                ProductSummary.class);

        assertThat(product).isEqualTo(new ProductSummary(7L, "Milk", 40));
    }

    @Test
    void aProductWithoutQuantityHasNone() throws Exception {
        assertThat(mapper.readValue("{\"id\":7,\"name\":\"Milk\",\"quantity\":null}", ProductSummary.class).quantity())
                .isNull();
    }
}
