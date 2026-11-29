package com.example.springapp.service;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.example.common.web.ConflictException;
import com.example.common.web.ServiceUnavailableException;
import com.example.springapp.client.InventoryClient;
import com.example.springapp.client.StockChangeRequest;
import com.example.springapp.client.VoidOperationRequest;
import com.example.springapp.client.VoidOperationResponse;
import com.example.springapp.service.StockReservationService.Batch;
import com.example.springapp.service.StockReservationService.Line;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.Mockito;
import org.mockito.junit.jupiter.MockitoExtension;
import org.slf4j.LoggerFactory;

import java.util.List;

import static com.example.springapp.service.OrdersServiceTest.feignError;
import static com.example.springapp.service.OrdersServiceTest.readTimeout;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class StockReservationServiceTest {

    private static final String UUID_RE = "[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}";
    private static final List<Line> THREE_LINES = List.of(new Line(1L, 2), new Line(2L, 5), new Line(3L, 1));

    @Mock
    InventoryClient inventoryClient;

    StockReservationService stock;
    Logger logger;
    ListAppender<ILoggingEvent> logs;

    @BeforeEach
    void setUp() {
        stock = new StockReservationService(inventoryClient);
        logger = (Logger) LoggerFactory.getLogger(StockReservationService.class);
        logs = new ListAppender<>();
        logs.start();
        logger.addAppender(logs);
    }

    @AfterEach
    void detachLogs() {
        logger.detachAppender(logs);
    }

    // ------------------------------------------------------------------ reserve

    @Test
    void reservationUsesOneRandomKeyPerAttemptAndOneOperationIdPerLine() {
        Batch first = stock.reserveAll(List.of(new Line(1L, 2), new Line(2L, 1)));
        Batch second = stock.reserveAll(List.of(new Line(1L, 1)));

        assertThat(first.key()).matches("rsv-" + UUID_RE);
        assertThat(second.key()).matches("rsv-" + UUID_RE).isNotEqualTo(first.key());
        assertThat(first.confirmed()).isEqualTo(2);
        assertThat(first.started()).isTrue();
        assertThat(first.voided()).isFalse();
        assertThat(calls()).containsExactly(
                "reduce 1 x2 " + first.key() + "-0", "reduce 2 x1 " + first.key() + "-1",
                "reduce 1 x1 " + second.key() + "-0");

        ArgumentCaptor<StockChangeRequest> captor = ArgumentCaptor.forClass(StockChangeRequest.class);
        verify(inventoryClient, times(3)).reduceStock(anyLong(), captor.capture());
        assertThat(captor.getAllValues()).allSatisfy(r -> {
            assertThat(r.performedBy()).isEqualTo("order-service");
            assertThat(r.notes()).isEqualTo("Reserved for a new order");
        });
    }

    @Test
    void reservationTimeoutVoidsEveryLineOfTheAttemptInReverseOrder() {
        lenient().doThrow(readTimeout()).when(inventoryClient).reduceStock(eq(2L), any());

        assertThatThrownBy(() -> stock.reserveAll(THREE_LINES))
                .isInstanceOf(ServiceUnavailableException.class)
                .hasMessage("Cannot reserve stock for product 2: inventory-service is unavailable");

        String key = key();
        // line 1 (timed out, outcome unknown) and line 2 (never sent) are voided as well as line 0
        assertThat(calls()).containsExactly("reduce 1 x2 " + key + "-0", "reduce 2 x5 " + key + "-1",
                "void 3 " + key + "-2", "void 2 " + key + "-1", "void 1 " + key + "-0");
        verify(inventoryClient, never()).releaseStock(anyLong(), any());
    }

    @Test
    void serverErrorWithUnknownOutcomeVoidsEveryLine() {
        lenient().doThrow(feignError(504, "Gateway Timeout")).when(inventoryClient).reduceStock(eq(1L), any());

        assertThatThrownBy(() -> stock.reserveAll(THREE_LINES)).isInstanceOf(ServiceUnavailableException.class);

        String key = key();
        assertThat(calls()).containsExactly("reduce 1 x2 " + key + "-0",
                "void 3 " + key + "-2", "void 2 " + key + "-1", "void 1 " + key + "-0");
    }

    @Test
    void unexpectedClientErrorVoidsEveryLineAndIs503() {
        lenient().doThrow(new IllegalStateException("no decoder")).when(inventoryClient).reduceStock(eq(3L), any());

        assertThatThrownBy(() -> stock.reserveAll(THREE_LINES)).isInstanceOf(ServiceUnavailableException.class);

        String key = key();
        assertThat(calls()).endsWith("void 3 " + key + "-2", "void 2 " + key + "-1", "void 1 " + key + "-0");
    }

    @Test
    void insufficientStockIs409AndVoidsEveryLine() {
        lenient().doThrow(feignError(409,
                        "{\"message\":\"Insufficient stock for product 2: requested 5, available 1\"}"))
                .when(inventoryClient).reduceStock(eq(2L), any());

        assertThatThrownBy(() -> stock.reserveAll(THREE_LINES))
                .isInstanceOf(ConflictException.class)
                .hasMessage("Cannot reserve 5 x product 2: Insufficient stock for product 2: requested 5, available 1");

        assertThat(calls()).filteredOn(c -> c.startsWith("void")).hasSize(3);
    }

    @Test
    void lockWaitConflictIsNotReportedAsInsufficientStock() {
        lenient().doThrow(feignError(409,
                        "{\"message\":\"The resource is being modified by another request; please retry\"}"))
                .when(inventoryClient).reduceStock(eq(1L), any());
        lenient().doThrow(feignError(409, "")).when(inventoryClient).reduceStock(eq(2L), any());

        assertThatThrownBy(() -> stock.reserveAll(List.of(new Line(1L, 2))))
                .isInstanceOf(ConflictException.class)
                .hasMessage("Cannot reserve 2 x product 1: "
                        + "The resource is being modified by another request; please retry");
        assertThatThrownBy(() -> stock.reserveAll(List.of(new Line(2L, 5))))
                .isInstanceOf(ConflictException.class)
                .hasMessage("Insufficient stock for product 2 (requested 5)");
    }

    @Test
    void missingInventoryRecordIs409AndVoidsEveryLine() {
        lenient().doThrow(feignError(404, "{\"message\":\"Inventory not found\"}"))
                .when(inventoryClient).reduceStock(eq(1L), any());

        assertThatThrownBy(() -> stock.reserveAll(THREE_LINES))
                .isInstanceOf(ConflictException.class)
                .hasMessage("Product 1 has no inventory record");

        assertThat(calls()).filteredOn(c -> c.startsWith("void")).hasSize(3);
    }

    @Test
    void failedVoidIsLoggedAtErrorAndTheRemainingVoidsStillRun() {
        lenient().doThrow(readTimeout()).when(inventoryClient).reduceStock(eq(2L), any());
        lenient().when(inventoryClient.voidOperation(argThat(r -> r != null && r.productId() == 2L)))
                .thenThrow(readTimeout());

        assertThatThrownBy(() -> stock.reserveAll(THREE_LINES)).isInstanceOf(ServiceUnavailableException.class);

        String key = key();
        assertThat(calls()).endsWith("void 3 " + key + "-2", "void 2 " + key + "-1", "void 1 " + key + "-0");
        assertThat(logs.list).filteredOn(e -> e.getLevel() == Level.ERROR)
                .anySatisfy(e -> assertThat(e.getFormattedMessage())
                        .contains("COMPENSATION FAILED")
                        .contains(key + "-1")
                        .contains("product 2"));
    }

    @Test
    void voidAllIsIdempotentAndLogsWhetherAnythingWasUndone() {
        when(inventoryClient.voidOperation(any())).thenReturn(new VoidOperationResponse("x", "VOIDED", true));
        Batch batch = stock.reserveAll(List.of(new Line(1L, 2), new Line(2L, 1)));

        stock.voidAll(batch, "test");
        stock.voidAll(batch, "test again");

        assertThat(batch.voided()).isTrue();
        assertThat(calls()).filteredOn(c -> c.startsWith("void"))
                .containsExactly("void 2 " + batch.key() + "-1", "void 1 " + batch.key() + "-0");
        assertThat(logs.list).anySatisfy(e -> assertThat(e.getFormattedMessage()).contains("undone"));
    }

    @Test
    void attemptThatNeverReachedInventoryIsNotVoided() {
        Batch batch = stock.newBatch(StockReservationService.CANCEL);

        stock.voidAll(batch, "cancel rejected before any stock call");
        stock.voidAll(null, "no attempt");

        assertThat(batch.key()).matches("cnl-" + UUID_RE);
        assertThat(batch.started()).isFalse();
        verifyNoInteractions(inventoryClient);
    }

    // ------------------------------------------------------------------ release

    @Test
    void releaseSkipsAMissingInventoryRecordAndCountsConfirmedLines() {
        lenient().doThrow(feignError(404, "")).when(inventoryClient).releaseStock(eq(1L), any());
        Batch batch = stock.newBatch(StockReservationService.CANCEL);

        stock.releaseAll(batch, List.of(new Line(1L, 2), new Line(2L, 1)), "Order #7 cancelled");

        assertThat(batch.confirmed()).isEqualTo(1);
        assertThat(calls()).containsExactly("release 1 x2 " + batch.key() + "-0", "release 2 x1 " + batch.key() + "-1");
        ArgumentCaptor<StockChangeRequest> captor = ArgumentCaptor.forClass(StockChangeRequest.class);
        verify(inventoryClient, times(2)).releaseStock(anyLong(), captor.capture());
        assertThat(captor.getAllValues()).allSatisfy(r -> {
            assertThat(r.performedBy()).isEqualTo("order-service");
            assertThat(r.notes()).isEqualTo("Order #7 cancelled");
        });
    }

    @Test
    void releaseFailureVoidsEveryLineOnceAndLaterUndoIsANoOp() {
        lenient().doThrow(feignError(500, "boom")).when(inventoryClient).releaseStock(eq(2L), any());
        Batch batch = stock.newBatch(StockReservationService.DELETE);

        assertThatThrownBy(() -> stock.releaseAll(batch, THREE_LINES, "Order #7 deleted"))
                .isInstanceOf(ServiceUnavailableException.class)
                .hasMessage("Cannot return stock for product 2: inventory-service is unavailable");
        stock.voidAll(batch, "caller compensates again");

        String key = batch.key();
        assertThat(key).matches("del-" + UUID_RE);
        assertThat(calls()).containsExactly("release 1 x2 " + key + "-0", "release 2 x5 " + key + "-1",
                "void 3 " + key + "-2", "void 2 " + key + "-1", "void 1 " + key + "-0");
        verify(inventoryClient, never()).reduceStock(anyLong(), any());
    }

    @Test
    void releaseConflictIsTranslatedAfterVoiding() {
        doThrow(feignError(409, "{\"message\":\"Stock operation x was voided\"}"))
                .when(inventoryClient).releaseStock(eq(1L), any());
        Batch batch = stock.newBatch(StockReservationService.CANCEL);

        assertThatThrownBy(() -> stock.releaseAll(batch, List.of(new Line(1L, 2)), "Order #7 cancelled"))
                .isInstanceOf(ConflictException.class)
                .hasMessageContaining("Cannot return stock for product 1");
        assertThat(batch.voided()).isTrue();
        verify(inventoryClient).voidOperation(new VoidOperationRequest(batch.key() + "-0", 1L));
    }

    @Test
    void anAttemptCannotBeReused() {
        Batch batch = stock.newBatch(StockReservationService.CANCEL);
        stock.releaseAll(batch, List.of(new Line(1L, 2)), "Order #7 cancelled");

        assertThatThrownBy(() -> stock.releaseAll(batch, List.of(new Line(1L, 2)), "Order #7 cancelled"))
                .isInstanceOf(IllegalStateException.class);
        verify(inventoryClient, times(1)).releaseStock(anyLong(), any());
    }

    // ------------------------------------------------------------------ helpers

    /**
     * Every call to inventory-service, in order: "reduce|release <productId> x<qty> <operationId>" or
     * "void <productId> <operationId>".
     */
    private List<String> calls() {
        return Mockito.mockingDetails(inventoryClient).getInvocations().stream().map(inv -> {
            Object[] args = inv.getArguments();
            return switch (inv.getMethod().getName()) {
                case "reduceStock", "releaseStock" -> {
                    StockChangeRequest r = (StockChangeRequest) args[1];
                    yield inv.getMethod().getName().replace("Stock", "") + " " + args[0] + " x" + r.quantity()
                            + " " + r.operationId();
                }
                case "voidOperation" -> "void " + ((VoidOperationRequest) args[0]).productId() + " "
                        + ((VoidOperationRequest) args[0]).operationId();
                default -> inv.getMethod().getName();
            };
        }).toList();
    }

    /** Key of the single reservation attempt seen by inventory-service. */
    private String key() {
        String first = calls().get(0);
        String operationId = first.substring(first.lastIndexOf(' ') + 1);
        String key = operationId.substring(0, operationId.lastIndexOf('-'));
        assertThat(key).matches("rsv-" + UUID_RE);
        return key;
    }
}
