package com.example.procurement.service;

import com.example.common.web.BadRequestException;
import com.example.common.web.ServiceUnavailableException;
import com.example.procurement.client.ProductClient;
import com.example.procurement.client.SupplierDto;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import static com.example.procurement.TestSupport.feignError;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class CatalogServiceTest {

    @Mock
    private ProductClient client;

    @Test
    void unknownSupplierIs400() {
        when(client.getSupplier("SUP-X")).thenThrow(feignError(404, "{\"message\":\"Supplier not found\"}"));
        assertThatThrownBy(() -> new CatalogService(client).requireSupplier("SUP-X"))
                .isInstanceOf(BadRequestException.class).hasMessageContaining("Unknown supplier");
    }

    @Test
    void unknownProductIs400() {
        when(client.getProduct(5L)).thenThrow(feignError(404, ""));
        assertThatThrownBy(() -> new CatalogService(client).requireProduct(5L))
                .isInstanceOf(BadRequestException.class).hasMessageContaining("Unknown product");
    }

    @Test
    void supplierIdThatProductServiceRejectsAsMalformedIsUnknownNotAnOutage() {
        // the firewall's JSON 400, or Tomcat's HTML 400 for a raw backslash
        when(client.getSupplier("vf-50%off")).thenThrow(feignError(400, "{\"message\":\"Malformed request URL\"}"));
        when(client.getSupplier("a\\b")).thenThrow(feignError(400, "<html><body>Bad Request</body></html>"));

        assertThatThrownBy(() -> new CatalogService(client).requireSupplier("vf-50%off"))
                .isInstanceOf(BadRequestException.class).hasMessage("Unknown supplier: vf-50%off");
        assertThatThrownBy(() -> new CatalogService(client).requireSupplier("a\\b"))
                .isInstanceOf(BadRequestException.class).hasMessageContaining("Unknown supplier");
        assertThat(new CatalogService(client).findSupplier("vf-50%off")).isEmpty();
    }

    @Test
    void otherClientErrorsOfTheSupplierLookupAreStill503() {
        when(client.getSupplier("SUP-1")).thenThrow(feignError(401, "{\"message\":\"Unauthorized\"}"));
        assertThatThrownBy(() -> new CatalogService(client).requireSupplier("SUP-1"))
                .isInstanceOf(ServiceUnavailableException.class);
    }

    @Test
    void outageIs503() {
        when(client.getSupplier("SUP-1")).thenThrow(feignError(503, "Load balancer does not contain an instance"));
        assertThatThrownBy(() -> new CatalogService(client).requireSupplier("SUP-1"))
                .isInstanceOf(ServiceUnavailableException.class);
    }

    @Test
    void knownSupplierIsReturned() {
        when(client.getSupplier("SUP-1")).thenReturn(new SupplierDto("SUP-1", "Acme"));
        assertThat(new CatalogService(client).requireSupplier("SUP-1").name()).isEqualTo("Acme");
    }
}
