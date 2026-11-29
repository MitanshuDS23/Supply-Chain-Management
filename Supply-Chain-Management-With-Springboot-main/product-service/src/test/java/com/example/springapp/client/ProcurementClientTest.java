package com.example.springapp.client;

import com.example.common.security.ServiceAuthFeignConfiguration;
import com.example.springapp.client.ProcurementClient.OpenPurchaseOrderCount;
import feign.Feign;
import feign.Request;
import feign.Response;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.http.HttpMessageConverters;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.cloud.openfeign.support.SpringDecoder;
import org.springframework.cloud.openfeign.support.SpringMvcContract;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

/** Contract C5: GET /purchase-orders/open-count?productId= on procurement-service, called as the service. */
class ProcurementClientTest {

    @Test
    void targetsProcurementServiceWithTheServiceToken() {
        FeignClient annotation = ProcurementClient.class.getAnnotation(FeignClient.class);

        // the SERVICE token's audience is the client name, so it must equal procurement-service's application name
        assertThat(annotation.name()).isEqualTo("procurement-service");
        assertThat(annotation.configuration()).containsExactly(ServiceAuthFeignConfiguration.class);
    }

    @Test
    void asksForTheOpenCountOfOneProductAndReadsTheAnswer() {
        AtomicReference<Request> sent = new AtomicReference<>();
        ProcurementClient client = Feign.builder()
                .contract(new SpringMvcContract())
                .decoder(new SpringDecoder(() -> new HttpMessageConverters(false,
                        List.of(new MappingJackson2HttpMessageConverter()))))
                .client((request, options) -> {
                    sent.set(request);
                    return Response.builder().status(200).request(request)
                            .headers(Map.of(HttpHeaders.CONTENT_TYPE, List.of(MediaType.APPLICATION_JSON_VALUE)))
                            .body("{\"productId\":7,\"openPurchaseOrders\":2}", StandardCharsets.UTF_8)
                            .build();
                })
                .target(ProcurementClient.class, "http://procurement-service");

        OpenPurchaseOrderCount answer = client.countOpenPurchaseOrders(7L);

        assertThat(sent.get().httpMethod()).isEqualTo(Request.HttpMethod.GET);
        assertThat(sent.get().url()).isEqualTo("http://procurement-service/purchase-orders/open-count?productId=7");
        assertThat(answer).isEqualTo(new OpenPurchaseOrderCount(7L, 2L));
    }
}
