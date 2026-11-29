package com.example.procurement.service;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.example.common.web.ConflictException;
import com.example.common.web.ServiceUnavailableException;
import com.example.procurement.client.InventoryClient;
import com.example.procurement.client.StockChangeRequest;
import com.example.procurement.client.StockOperationVoidResult;
import com.example.procurement.client.VoidStockOperationRequest;
import com.example.procurement.service.InventoryRestocker.RestockAttempt;
import com.example.procurement.service.InventoryRestocker.StockLine;
import com.example.procurement.service.InventoryRestocker.VoidOutcome;
import feign.Request;
import feign.RetryableException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.slf4j.LoggerFactory;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

import static com.example.procurement.TestSupport.feignError;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

// Lenient: the mock is stubbed for specific product ids and called with others on purpose.
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class InventoryRestockerTest {

    private static final String PO = "PO-20261116-0003";
    /** The inventory contract: at most 100 characters of [A-Za-z0-9:._-]. */
    private static final Pattern OPERATION_ID = Pattern.compile("rcv-[0-9a-f-]{36}-\\d+");
    /** inventory-service's answer when a row lock wait times out (scm-common maps it to 409). */
    private static final String PLEASE_RETRY =
            "{\"message\":\"The resource is being modified by another request; please retry\"}";

    @Mock
    private InventoryClient inventory;

    /** Pauses the restocker asked for before retrying a void; they advance the fake clock instead of sleeping. */
    private final List<Long> pauses = new ArrayList<>();
    private long clock;
    private ListAppender<ILoggingEvent> logs;

    @BeforeEach
    void captureLogs() {
        logs = new ListAppender<>();
        logs.start();
        restockerLogger().addAppender(logs);
    }

    @AfterEach
    void stopCapturingLogs() {
        restockerLogger().detachAppender(logs);
    }

    private static ch.qos.logback.classic.Logger restockerLogger() {
        return (ch.qos.logback.classic.Logger) LoggerFactory.getLogger(InventoryRestocker.class);
    }

    private InventoryRestocker restocker() {
        return new InventoryRestocker(inventory) {
            @Override
            long nowMillis() {
                return clock;
            }

            @Override
            boolean pause(long millis) {
                pauses.add(millis);
                clock += millis;
                return true;
            }
        };
    }

    private List<String> errors() {
        return logs.list.stream().filter(e -> e.getLevel() == Level.ERROR).map(ILoggingEvent::getFormattedMessage)
                .toList();
    }

    private List<String> allLogMessages() {
        return logs.list.stream().map(ILoggingEvent::getFormattedMessage).toList();
    }

    private List<StockChangeRequest> restockBodies(int expectedCalls) {
        ArgumentCaptor<StockChangeRequest> body = ArgumentCaptor.forClass(StockChangeRequest.class);
        verify(inventory, times(expectedCalls)).restock(any(), body.capture());
        return body.getAllValues();
    }

    private List<VoidStockOperationRequest> voids(int expectedCalls) {
        ArgumentCaptor<VoidStockOperationRequest> body = ArgumentCaptor.forClass(VoidStockOperationRequest.class);
        verify(inventory, times(expectedCalls)).voidOperation(body.capture());
        return body.getAllValues();
    }

    private void voidReports(long productId, boolean applied) {
        when(inventory.voidOperation(argThat(r -> r != null && r.productId() == productId)))
                .thenAnswer(inv -> new StockOperationVoidResult(
                        inv.<VoidStockOperationRequest>getArgument(0).operationId(), "VOIDED", applied));
    }

    private void voidFails(long productId, RuntimeException failure) {
        doThrow(failure).when(inventory).voidOperation(argThat(r -> r != null && r.productId() == productId));
    }

    private static RetryableException readTimeout() {
        Request request = Request.create(Request.HttpMethod.PUT, "http://inventory", Map.of(), null,
                StandardCharsets.UTF_8, null);
        return new RetryableException(-1, "Read timed out", Request.HttpMethod.PUT, null, request);
    }

    /** Operation id of line {@code index} of the attempt whose line 0 was booked as {@code firstOperationId}. */
    private static String lineOperationId(String firstOperationId, int index) {
        return firstOperationId.replaceFirst("-0$", "-" + index);
    }

    @Test
    void restocksEveryLineWithItsOwnOperationIdOfOneAttempt() {
        RestockAttempt attempt = restocker().restockAll(PO, List.of(new StockLine(1L, 5), new StockLine(2L, 3)));

        List<StockChangeRequest> bodies = restockBodies(2);
        verify(inventory).restock(eq(1L), eq(bodies.get(0)));
        verify(inventory).restock(eq(2L), eq(bodies.get(1)));
        assertThat(bodies.get(0).quantity()).isEqualTo(5);
        assertThat(bodies.get(0).performedBy()).isEqualTo("po:" + PO);
        assertThat(bodies.get(0).notes()).contains(PO);
        assertThat(bodies).extracting(StockChangeRequest::operationId)
                .containsExactly(attempt.operationId(0), attempt.operationId(1))
                .allMatch(id -> OPERATION_ID.matcher(id).matches() && id.length() <= 100);
        assertThat(attempt.operationId(0)).isEqualTo("rcv-" + attempt.attemptKey() + "-0");
        assertThat(attempt.poNumber()).isEqualTo(PO);
        verify(inventory, never()).voidOperation(any());
    }

    @Test
    void everyAttemptUsesAFreshKey() {
        RestockAttempt first = restocker().restockAll(PO, List.of(new StockLine(1L, 5)));
        RestockAttempt retry = restocker().restockAll(PO, List.of(new StockLine(1L, 5)));
        assertThat(retry.attemptKey()).isNotEqualTo(first.attemptKey());
        assertThat(retry.operationId(0)).isNotEqualTo(first.operationId(0));
    }

    @Test
    void failureMidwayVoidsEveryLineOfTheAttemptInReverseOrderAndPropagates409() {
        doThrow(feignError(409, "{\"message\":\"Exceeds max capacity\"}")).when(inventory).restock(eq(3L), any());
        voidReports(1L, true);
        voidReports(2L, true);
        voidReports(3L, false);
        voidReports(4L, false);

        assertThatThrownBy(() -> restocker().restockAll(PO,
                List.of(new StockLine(1L, 5), new StockLine(2L, 3), new StockLine(3L, 7), new StockLine(4L, 1))))
                .isInstanceOf(ConflictException.class)
                .hasMessageContaining("Exceeds max capacity")
                .hasMessageContaining("2 already restocked line(s) were reversed")
                .hasMessageContaining("is unchanged");

        verify(inventory, never()).restock(eq(4L), any());
        List<StockChangeRequest> sent = restockBodies(3);
        List<VoidStockOperationRequest> voided = voids(4);
        // all four lines, attempted or not, last line first, with the operation ids of this attempt
        assertThat(voided).extracting(VoidStockOperationRequest::productId).containsExactly(4L, 3L, 2L, 1L);
        assertThat(voided.get(3).operationId()).isEqualTo(sent.get(0).operationId());
        assertThat(voided.get(2).operationId()).isEqualTo(sent.get(1).operationId());
        assertThat(voided.get(1).operationId()).isEqualTo(sent.get(2).operationId());
        assertThat(voided.get(0).operationId()).isEqualTo(sent.get(0).operationId().replaceFirst("-0$", "-3"));
        assertThat(errors()).isEmpty();
        assertThat(pauses).isEmpty();
    }

    @Test
    void timeoutWithUnknownOutcomeIs503AndAlsoVoidsTheTimedOutLine() {
        doThrow(readTimeout()).when(inventory).restock(eq(2L), any());
        voidReports(1L, true);
        voidReports(2L, true); // the timed-out restock did commit in the end: the void reverses it

        assertThatThrownBy(() -> restocker().restockAll(PO, List.of(new StockLine(1L, 5), new StockLine(2L, 1))))
                .isInstanceOf(ServiceUnavailableException.class)
                .hasMessageContaining("2 already restocked line(s) were reversed");

        List<StockChangeRequest> sent = restockBodies(2);
        assertThat(voids(2)).extracting(VoidStockOperationRequest::operationId)
                .containsExactly(sent.get(1).operationId(), sent.get(0).operationId());
    }

    @Test
    void outageOnTheFirstLineIs503AndStillVoidsIt() {
        doThrow(feignError(503, "")).when(inventory).restock(eq(1L), any());
        voidReports(1L, false);
        assertThatThrownBy(() -> restocker().restockAll(PO, List.of(new StockLine(1L, 5))))
                .isInstanceOf(ServiceUnavailableException.class)
                .hasMessageNotContaining("reversed")
                .hasMessageContaining("No stock was booked; purchase order " + PO + " is unchanged");
        assertThat(voids(1)).singleElement()
                .satisfies(v -> assertThat(v.operationId()).isEqualTo(restockBodies(1).get(0).operationId()));
    }

    @Test
    void failedVoidDoesNotMaskTheOriginalErrorNorStopTheOtherVoids() {
        doThrow(feignError(404, "{\"message\":\"Inventory not found\"}")).when(inventory).restock(eq(3L), any());
        voidReports(1L, true);
        voidFails(2L, feignError(409, "{\"message\":\"Cannot void: stock already consumed\"}"));

        assertThatThrownBy(() -> restocker().restockAll(PO,
                List.of(new StockLine(1L, 5), new StockLine(2L, 1), new StockLine(3L, 2))))
                .isInstanceOf(ConflictException.class)
                .hasMessageContaining("Inventory not found")
                .hasMessageContaining("1 already restocked line(s) were reversed")
                .hasMessageContaining("1 line(s) could not be reversed");

        // "stock already consumed" is a definite answer: not retried
        assertThat(voids(3)).extracting(VoidStockOperationRequest::productId).containsExactly(3L, 2L, 1L);
        assertThat(pauses).isEmpty();
        String confirmedLine = lineOperationId(restockBodies(3).get(0).operationId(), 1);
        assertThat(errors()).singleElement().asString()
                .contains("COMPENSATION FAILED", confirmedLine, "product 2 x1", "confirmed by inventory-service",
                        "stock already consumed", "scm_inventory.stock_operations", "POST /inventory/operations/void");
    }

    /** R-COMP-alarm: a line inventory rejected, and lines never sent, booked nothing even if their voids fail. */
    @Test
    void failedVoidsOfARejectedLineAndOfUnsentLinesAreNotReportedForReconciliation() {
        doThrow(feignError(409, PLEASE_RETRY)).when(inventory).restock(eq(1L), any());
        doThrow(feignError(409, PLEASE_RETRY)).when(inventory).voidOperation(any());

        assertThatThrownBy(() -> restocker().restockAll(PO,
                List.of(new StockLine(1L, 5), new StockLine(2L, 3), new StockLine(3L, 7))))
                .isInstanceOf(ConflictException.class)
                .hasMessageContaining("Restock of product 1 failed: The resource is being modified by another request; "
                        + "please retry")
                .hasMessageContaining("No stock was booked; purchase order " + PO + " is unchanged")
                .hasMessageNotContaining("could not be reversed")
                .hasMessageNotContaining("COMPENSATION FAILED")
                .hasMessageNotContaining("Manual");

        String rejected = restockBodies(1).get(0).operationId();
        // every line is still voided once, last first, but none is retried: nothing can be left behind
        assertThat(voids(3)).extracting(VoidStockOperationRequest::operationId)
                .containsExactly(lineOperationId(rejected, 2), lineOperationId(rejected, 1), rejected);
        assertThat(pauses).isEmpty();

        List<String> errors = errors();
        assertThat(errors).hasSize(3).allSatisfy(message -> assertThat(message)
                .contains("Could not void stock operation", "Nothing was booked", "no correction is needed")
                .doesNotContain("COMPENSATION FAILED")
                .doesNotContainIgnoringCase("manual")
                .doesNotContain("could not be reversed"));
        assertThat(errors.get(0)).contains(lineOperationId(rejected, 2), "product 3 x7", "never sent");
        assertThat(errors.get(1)).contains(lineOperationId(rejected, 1), "product 2 x3", "never sent");
        assertThat(errors.get(2)).contains(rejected, "product 1 x5", "rejected by inventory-service with status 409");
        assertThat(allLogMessages()).isNotEmpty().noneSatisfy(message -> assertThat(message)
                .containsAnyOf("COMPENSATION FAILED", "Manual", "manual", "could not be reversed", "reconciliation"));
    }

    @Test
    void confirmedLineWhoseVoidKeepsHittingABusyRowIsRetriedTwiceThenReportedForReconciliation() {
        doThrow(feignError(404, "{\"message\":\"Inventory not found\"}")).when(inventory).restock(eq(2L), any());
        voidReports(2L, false);
        voidFails(1L, feignError(409, PLEASE_RETRY));

        assertThatThrownBy(() -> restocker().restockAll(PO, List.of(new StockLine(1L, 5), new StockLine(2L, 3))))
                .isInstanceOf(ConflictException.class)
                .hasMessageContaining("1 line(s) could not be reversed and were logged for reconciliation")
                .hasMessageNotContaining("No stock was booked");

        assertThat(voids(4)).extracting(VoidStockOperationRequest::productId).containsExactly(2L, 1L, 1L, 1L);
        assertThat(pauses).containsExactly(500L, 1_500L);
        String confirmed = restockBodies(2).get(0).operationId();
        assertThat(errors()).singleElement().asString()
                .contains("COMPENSATION FAILED for " + PO, confirmed, "product 1 x5", "after 3 attempt(s)",
                        "please retry", "scm_inventory.stock_operations", "operation_id '" + confirmed + "'",
                        "POST /inventory/operations/void with operationId '" + confirmed + "' and productId 1");
    }

    @Test
    void voidThatSucceedsOnRetryCountsAsReversed() {
        doThrow(feignError(409, "{\"message\":\"Exceeds max capacity\"}")).when(inventory).restock(eq(2L), any());
        voidReports(2L, false);
        when(inventory.voidOperation(argThat(r -> r != null && r.productId() == 1L)))
                .thenThrow(feignError(503, ""))
                .thenAnswer(inv -> new StockOperationVoidResult(
                        inv.<VoidStockOperationRequest>getArgument(0).operationId(), "VOIDED", true));

        assertThatThrownBy(() -> restocker().restockAll(PO, List.of(new StockLine(1L, 5), new StockLine(2L, 3))))
                .isInstanceOf(ConflictException.class)
                .hasMessageContaining("1 already restocked line(s) were reversed")
                .hasMessageNotContaining("could not be reversed");

        voids(3);
        assertThat(pauses).containsExactly(500L);
        assertThat(errors()).isEmpty();
    }

    @Test
    void lineWithUnknownOutcomeIsRetriedAndReportedButALineNeverSentIsNot() {
        doThrow(readTimeout()).when(inventory).restock(eq(2L), any());
        doThrow(feignError(503, "")).when(inventory).voidOperation(any());

        assertThatThrownBy(() -> restocker().restockAll(PO,
                List.of(new StockLine(1L, 2), new StockLine(2L, 4), new StockLine(3L, 6))))
                .isInstanceOf(ServiceUnavailableException.class)
                .hasMessageContaining("2 line(s) could not be reversed and were logged for reconciliation");

        // never sent: one void; unknown outcome and confirmed: 3 tries each
        assertThat(voids(7)).extracting(VoidStockOperationRequest::productId)
                .containsExactly(3L, 2L, 2L, 2L, 1L, 1L, 1L);
        assertThat(pauses).containsExactly(500L, 1_500L, 500L, 1_500L);
        String first = restockBodies(2).get(0).operationId();
        List<String> errors = errors();
        assertThat(errors).hasSize(3);
        assertThat(errors.get(0)).contains(lineOperationId(first, 2), "Nothing was booked", "never sent")
                .doesNotContain("COMPENSATION FAILED");
        assertThat(errors.get(1)).contains("COMPENSATION FAILED", lineOperationId(first, 1), "product 2 x4",
                "without a definite answer (status -1), so it may have been booked");
        assertThat(errors.get(2)).contains("COMPENSATION FAILED", first, "product 1 x2", "confirmed");
    }

    @Test
    void retriesStopOnceTheRetryBudgetIsSpentButEveryLineIsStillVoided() {
        doThrow(feignError(503, "")).when(inventory).restock(eq(3L), any());
        doAnswer(inv -> {
            clock += 10_000; // each void hangs until the read timeout
            throw readTimeout();
        }).when(inventory).voidOperation(any());

        assertThatThrownBy(() -> restocker().restockAll(PO,
                List.of(new StockLine(1L, 1), new StockLine(2L, 1), new StockLine(3L, 1))))
                .isInstanceOf(ServiceUnavailableException.class)
                .hasMessageContaining("3 line(s) could not be reversed");

        // line 3: tried at 0 s and, after 0.5 s, at 10.5 s; a retry at 22 s would be past the 15 s budget
        assertThat(voids(4)).extracting(VoidStockOperationRequest::productId).containsExactly(3L, 3L, 2L, 1L);
        assertThat(pauses).containsExactly(500L);
        assertThat(errors()).hasSize(3).allSatisfy(message -> assertThat(message).contains("COMPENSATION FAILED"));
    }

    @Test
    void voidAllVoidsEveryLineOfACompletedAttempt() {
        RestockAttempt attempt = restocker().restockAll(PO, List.of(new StockLine(1L, 5), new StockLine(2L, 3)));
        voidReports(1L, true);
        voidReports(2L, true);

        VoidOutcome outcome = restocker().voidAll(attempt);

        assertThat(outcome).isEqualTo(new VoidOutcome(2, 0, 0));
        assertThat(voids(2)).extracting(VoidStockOperationRequest::operationId)
                .containsExactly(attempt.operationId(1), attempt.operationId(0));
    }

    @Test
    void voidAllTreatsEveryLineOfACompletedAttemptAsBooked() {
        RestockAttempt attempt = restocker().restockAll(PO, List.of(new StockLine(1L, 5), new StockLine(2L, 3)));
        voidReports(2L, true);
        voidFails(1L, feignError(409, "{\"message\":\"Cannot void: stock already consumed\"}"));

        VoidOutcome outcome = restocker().voidAll(attempt);

        assertThat(outcome).isEqualTo(new VoidOutcome(1, 1, 0));
        assertThat(errors()).singleElement().asString()
                .contains("COMPENSATION FAILED", attempt.operationId(0), "product 1 x5");
    }

    @ParameterizedTest(name = "restock failed with {0} -> may have been booked: {1}")
    @CsvSource({ "-1, true", "500, true", "503, true", "504, true", "400, false", "401, false", "403, false",
            "404, false", "409, false", "422, false" })
    void onlyAFailureWithoutADefiniteAnswerMayHaveBooked(int status, boolean mayBeBooked) {
        assertThat(InventoryRestocker.mayBeBooked(status)).isEqualTo(mayBeBooked);
    }

    @ParameterizedTest(name = "void failed with {0} \"{1}\" -> retry: {2}")
    @CsvSource({ "-1, service unreachable, true", "503, HTTP 503, true", "500, boom, true",
            "409, The resource is being modified by another request; please retry, true",
            "409, Cannot void x: stock already consumed, false", "404, Not found, false", "400, Validation failed, false",
            "403, Forbidden, false" })
    void onlyTransientVoidFailuresAreRetried(int status, String detail, boolean retryable) {
        assertThat(InventoryRestocker.isRetryable(status, detail)).isEqualTo(retryable);
    }
}
