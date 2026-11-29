package com.example.springapp.dto;

import com.example.springapp.models.Inventory;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import jakarta.validation.ValidatorFactory;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.LongStream;

import static org.assertj.core.api.Assertions.assertThat;

/** Request validation and JSON shapes of the idempotent stock operations and the batch sales rates. */
class RequestContractTest {

    private static ValidatorFactory factory;
    private static Validator validator;
    private final ObjectMapper mapper = new ObjectMapper().registerModule(new JavaTimeModule())
            .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);

    @BeforeAll
    static void createValidator() {
        factory = Validation.buildDefaultValidatorFactory();
        validator = factory.getValidator();
    }

    @AfterAll
    static void closeValidator() {
        factory.close();
    }

    private static Set<String> invalidFields(Object request) {
        Set<ConstraintViolation<Object>> violations = validator.validate(request);
        return violations.stream().map(v -> v.getPropertyPath().toString()).collect(Collectors.toSet());
    }

    @Test
    void operationIdIsOptionalAndRestrictedToSafeCharacters() {
        assertThat(invalidFields(new StockChangeRequest(1, null, null))).isEmpty();
        for (String valid : List.of("rsv-3f2a9c1e-0b8d-4c2e-9a8f-1d2e3f4a5b6c-0", "po:PO-20261116-0001.rcv_2")) {
            assertThat(invalidFields(new StockChangeRequest(1, null, null, null, valid))).as(valid).isEmpty();
        }
        for (String invalid : List.of("", "has space", "a/b", "x".repeat(101), "ünïcode")) {
            assertThat(invalidFields(new StockChangeRequest(1, null, null, null, invalid))).as(invalid)
                    .containsExactly("operationId");
        }
    }

    @Test
    void voidNeedsAnOperationIdAndAProduct() {
        assertThat(invalidFields(new VoidOperationRequest("cnl-1-0", 5L))).isEmpty();
        assertThat(invalidFields(new VoidOperationRequest(null, null))).containsExactlyInAnyOrder("operationId",
                "productId");
        assertThat(invalidFields(new VoidOperationRequest("a b", 0L))).containsExactlyInAnyOrder("operationId",
                "productId");
    }

    @Test
    void batchSalesRatesTakeAtMost500IdsAndDefaultTo30Days() {
        List<Long> max = LongStream.rangeClosed(1, 500).boxed().toList();
        List<Long> tooMany = LongStream.rangeClosed(1, 501).boxed().toList();
        List<Long> withNull = new ArrayList<>(Arrays.asList(1L, null));

        assertThat(invalidFields(new SalesRatesRequest(max, null))).isEmpty();
        assertThat(new SalesRatesRequest(max, null).daysOrDefault()).isEqualTo(30);
        assertThat(new SalesRatesRequest(max, 7).daysOrDefault()).isEqualTo(7);
        assertThat(invalidFields(new SalesRatesRequest(tooMany, 30))).containsExactly("productIds");
        assertThat(invalidFields(new SalesRatesRequest(null, 30))).containsExactly("productIds");
        assertThat(invalidFields(new SalesRatesRequest(withNull, 30))).hasSize(1);
        assertThat(invalidFields(new SalesRatesRequest(List.of(0L), 30))).hasSize(1);
        assertThat(invalidFields(new SalesRatesRequest(max, 0))).containsExactly("days");
        assertThat(invalidFields(new SalesRatesRequest(max, 3651))).containsExactly("days");
    }

    @Test
    void stockChangeJsonCarriesTheOperationId() throws Exception {
        StockChangeRequest request = mapper.readValue(
                "{\"quantity\":2,\"performedBy\":\"order-service\",\"notes\":\"Order #7 placed\","
                        + "\"operationId\":\"rsv-abc-0\"}", StockChangeRequest.class);
        StockChangeRequest legacy = mapper.readValue("{\"quantity\":2,\"transactionType\":\"DAMAGED\"}",
                StockChangeRequest.class);

        assertThat(request).isEqualTo(new StockChangeRequest(2, "order-service", "Order #7 placed", null,
                "rsv-abc-0"));
        assertThat(legacy.operationId()).isNull();
        assertThat(legacy.transactionType()).isEqualTo("DAMAGED");
    }

    @Test
    void batchRequestJsonIsReadWithAndWithoutDays() throws Exception {
        assertThat(mapper.readValue("{\"productIds\":[1,2],\"days\":7}", SalesRatesRequest.class))
                .isEqualTo(new SalesRatesRequest(List.of(1L, 2L), 7));
        assertThat(mapper.readValue("{\"productIds\":[3]}", SalesRatesRequest.class).daysOrDefault()).isEqualTo(30);
    }

    @Test
    void voidResponseJsonMatchesTheContract() throws Exception {
        Inventory inventory = new Inventory();
        inventory.setProductId(5L);
        inventory.setCurrentStock(15);
        inventory.setReorderLevel(10);
        inventory.setMaxCapacity(100);

        JsonNode reversed = mapper.valueToTree(VoidOperationResponse.reversed("rsv-1-0", inventory));
        JsonNode nothing = mapper.valueToTree(VoidOperationResponse.nothingToReverse("rsv-1-1"));

        assertThat(reversed.get("operationId").asText()).isEqualTo("rsv-1-0");
        assertThat(reversed.get("status").asText()).isEqualTo("VOIDED");
        assertThat(reversed.get("applied").asBoolean()).isTrue();
        assertThat(reversed.get("inventory").get("currentStock").asInt()).isEqualTo(15);
        assertThat(reversed.get("inventory").get("lowStock").asBoolean()).isFalse();
        assertThat(nothing.toString()).isEqualTo("{\"operationId\":\"rsv-1-1\",\"status\":\"VOIDED\",\"applied\":false}");
    }
}
