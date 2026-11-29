package com.example.procurement.service;

import com.example.common.web.BadRequestException;
import com.example.common.web.ConflictException;
import com.example.common.web.ForbiddenException;
import com.example.common.web.ResourceNotFoundException;
import com.example.common.web.ServiceUnavailableException;
import com.example.procurement.client.ProductDto;
import com.example.procurement.client.SupplierDto;
import com.example.procurement.domain.PurchaseOrder;
import com.example.procurement.domain.PurchaseOrderStatus;
import com.example.procurement.dto.CreatePurchaseOrderRequest;
import com.example.procurement.dto.OpenPurchaseOrderCount;
import com.example.procurement.dto.PurchaseOrderItemRequest;
import com.example.procurement.dto.PurchaseOrderResponse;
import com.example.procurement.dto.PurchaseOrderSummary;
import com.example.procurement.dto.ReceiveItemRequest;
import com.example.procurement.dto.ReceiveRequest;
import com.example.procurement.dto.UpdatePurchaseOrderRequest;
import com.example.procurement.events.ProcurementEventPublisher;
import com.example.procurement.repository.PurchaseOrderRepository;
import com.example.procurement.service.InventoryRestocker.RestockAttempt;
import com.example.procurement.service.InventoryRestocker.StockLine;
import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.CriteriaQuery;
import jakarta.persistence.criteria.Path;
import jakarta.persistence.criteria.Root;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

import static com.example.procurement.TestSupport.authenticate;
import static com.example.procurement.TestSupport.authenticateSupplier;
import static com.example.procurement.TestSupport.clearAuthentication;
import static com.example.procurement.TestSupport.item;
import static com.example.procurement.TestSupport.purchaseOrder;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class PurchaseOrderServiceTest {

    @Mock
    private PurchaseOrderRepository repository;
    @Mock
    private CatalogService catalog;
    @Mock
    private InventoryRestocker restocker;
    @Mock
    private ProcurementEventPublisher events;

    private PurchaseOrderService service;

    @BeforeEach
    void setUp() {
        service = new PurchaseOrderService(repository, catalog, restocker, events);
        lenient().when(repository.save(any(PurchaseOrder.class))).thenAnswer(inv -> {
            PurchaseOrder po = inv.getArgument(0);
            if (po.getId() == null) {
                po.setId(7L);
                po.setCreatedAt(Instant.parse("2026-11-16T10:00:00Z"));
            }
            return po;
        });
        lenient().when(repository.saveAndFlush(any(PurchaseOrder.class))).thenAnswer(inv -> inv.getArgument(0));
        authenticate("officer", "PROCUREMENT_OFFICER");
    }

    @AfterEach
    void tearDown() {
        clearAuthentication();
    }

    private void givenPo(PurchaseOrder po) {
        lenient().when(repository.findByIdForUpdate(po.getId())).thenReturn(Optional.of(po));
        lenient().when(repository.findWithItemsById(po.getId())).thenReturn(Optional.of(po));
    }

    @SuppressWarnings("unchecked")
    private Specification<PurchaseOrder> listedSpecification() {
        ArgumentCaptor<Specification<PurchaseOrder>> spec = ArgumentCaptor.forClass(Specification.class);
        verify(repository).findAll(spec.capture(), any(Pageable.class));
        return spec.getValue();
    }

    /** The supplier_id value the list specification filters on, or null if it does not filter on the supplier. */
    @SuppressWarnings("unchecked")
    private static Object supplierFilterOf(Specification<PurchaseOrder> spec) {
        Root<PurchaseOrder> root = mock(Root.class);
        CriteriaBuilder cb = mock(CriteriaBuilder.class);
        Path<Object> supplierPath = mock(Path.class);
        lenient().when(root.get("supplierId")).thenReturn(supplierPath);
        spec.toPredicate(root, mock(CriteriaQuery.class), cb);
        ArgumentCaptor<Object> value = ArgumentCaptor.forClass(Object.class);
        verify(cb, org.mockito.Mockito.atMost(1)).equal(eq(supplierPath), value.capture());
        return value.getAllValues().isEmpty() ? null : value.getValue();
    }

    @Nested
    class Create {

        @Test
        void mergesDuplicateProductsDefaultsUnitCostAndNumbersThePo() {
            when(catalog.requireSupplier("SUP-1001")).thenReturn(new SupplierDto("SUP-1001", "Fresh Farms"));
            when(catalog.requireProduct(1L)).thenReturn(new ProductDto(1L, "Milk", new BigDecimal("2.5"), "SUP-1001", "Fresh Farms"));
            when(catalog.requireProduct(2L)).thenReturn(new ProductDto(2L, "Bread", new BigDecimal("1.20"), "SUP-1001", "Fresh Farms"));

            PurchaseOrderResponse po = service.create(new CreatePurchaseOrderRequest(" SUP-1001 ", null, "weekly",
                    List.of(new PurchaseOrderItemRequest(1L, 10, null),
                            new PurchaseOrderItemRequest(2L, 5, new BigDecimal("1.00")),
                            new PurchaseOrderItemRequest(1L, 4, null))));

            assertThat(po.poNumber()).isEqualTo("PO-20261116-0007");
            assertThat(po.status()).isEqualTo(PurchaseOrderStatus.DRAFT);
            assertThat(po.createdBy()).isEqualTo("officer");
            assertThat(po.autoGenerated()).isFalse();
            assertThat(po.supplierName()).isEqualTo("Fresh Farms");
            assertThat(po.items()).hasSize(2);
            assertThat(po.items().get(0).productName()).isEqualTo("Milk");
            assertThat(po.items().get(0).quantity()).isEqualTo(14);
            assertThat(po.items().get(0).unitCost()).isEqualTo(new BigDecimal("2.50"));
            assertThat(po.items().get(0).lineTotal()).isEqualTo(new BigDecimal("35.00"));
            assertThat(po.items().get(1).unitCost()).isEqualTo(new BigDecimal("1.00"));
            assertThat(po.totalAmount()).isEqualTo(new BigDecimal("40.00"));
            verify(catalog).requireProduct(1L); // merged: looked up once
            verify(events).publish(any(PurchaseOrder.class));
        }

        @Test
        void recordsTheCreatorAmongTheAuthors() {
            authenticate("Procurement", "PROCUREMENT_OFFICER");
            when(catalog.requireSupplier("SUP-1001")).thenReturn(new SupplierDto("SUP-1001", "Fresh Farms"));
            when(catalog.requireProduct(1L)).thenReturn(new ProductDto(1L, "Milk", new BigDecimal("2.5"), "SUP-1001", null));

            service.create(new CreatePurchaseOrderRequest("SUP-1001", null, null,
                    List.of(new PurchaseOrderItemRequest(1L, 1, null))));

            ArgumentCaptor<PurchaseOrder> saved = ArgumentCaptor.forClass(PurchaseOrder.class);
            verify(repository).save(saved.capture());
            assertThat(saved.getValue().getCreatedBy()).isEqualTo("Procurement");
            assertThat(saved.getValue().getEditors()).containsExactly("procurement");
        }

        @Test
        void unknownSupplierIsRejectedAndNothingSaved() {
            when(catalog.requireSupplier("SUP-X")).thenThrow(new BadRequestException("Unknown supplier: SUP-X"));
            assertThatThrownBy(() -> service.create(new CreatePurchaseOrderRequest("SUP-X", null, null,
                    List.of(new PurchaseOrderItemRequest(1L, 1, null)))))
                    .isInstanceOf(BadRequestException.class).hasMessageContaining("Unknown supplier");
            verify(repository, never()).save(any());
            verifyNoInteractions(events);
        }

        @Test
        void conflictingUnitCostsForTheSameProductAreRejected() {
            when(catalog.requireSupplier("SUP-1001")).thenReturn(new SupplierDto("SUP-1001", "Fresh Farms"));
            assertThatThrownBy(() -> service.create(new CreatePurchaseOrderRequest("SUP-1001", null, null,
                    List.of(new PurchaseOrderItemRequest(1L, 1, new BigDecimal("2.00")),
                            new PurchaseOrderItemRequest(1L, 1, new BigDecimal("3.00"))))))
                    .isInstanceOf(BadRequestException.class);
            verify(repository, never()).save(any());
        }

        @Test
        void productServiceOutageIs503() {
            when(catalog.requireSupplier("SUP-1001")).thenReturn(new SupplierDto("SUP-1001", "Fresh Farms"));
            when(catalog.requireProduct(1L)).thenThrow(new ServiceUnavailableException("down"));
            assertThatThrownBy(() -> service.create(new CreatePurchaseOrderRequest("SUP-1001", null, null,
                    List.of(new PurchaseOrderItemRequest(1L, 1, null)))))
                    .isInstanceOf(ServiceUnavailableException.class);
            verify(repository, never()).save(any());
        }
    }

    @Nested
    class Update {

        @Test
        void onlyDraftsCanBeEdited() {
            givenPo(purchaseOrder(1, PurchaseOrderStatus.PENDING_APPROVAL, "officer", List.of(item(1, 5, 0, "2.00"))));
            assertThatThrownBy(() -> service.update(1L, new UpdatePurchaseOrderRequest(null, null, "x", null)))
                    .isInstanceOf(ConflictException.class);
        }

        @Test
        void replacingItemsReconcilesLinesInPlace() {
            PurchaseOrder po = purchaseOrder(1, PurchaseOrderStatus.DRAFT, "officer",
                    List.of(item(1, 5, 0, "2.00"), item(2, 3, 0, "1.00")));
            givenPo(po);
            var milk = po.getItems().get(0);
            when(catalog.requireProduct(1L)).thenReturn(new ProductDto(1L, "Milk", new BigDecimal("2.00"), "SUP-1001", null));
            when(catalog.requireProduct(3L)).thenReturn(new ProductDto(3L, "Eggs", new BigDecimal("4.00"), "SUP-1001", null));

            PurchaseOrderResponse updated = service.update(1L, new UpdatePurchaseOrderRequest(null, null, null,
                    List.of(new PurchaseOrderItemRequest(1L, 10, null), new PurchaseOrderItemRequest(3L, 1, null))));

            assertThat(updated.items()).extracting("productId").containsExactly(1L, 3L);
            assertThat(po.getItems().get(0)).isSameAs(milk);
            assertThat(updated.totalAmount()).isEqualTo(new BigDecimal("24.00"));
        }

        @Test
        void recordsTheEditor() {
            PurchaseOrder po = purchaseOrder(1, PurchaseOrderStatus.DRAFT, "officer", List.of(item(1, 5, 0, "2.00")));
            givenPo(po);
            authenticate("manager", "MANAGER");
            service.update(1L, new UpdatePurchaseOrderRequest(null, null, "rush order", null));
            assertThat(po.getLastModifiedBy()).isEqualTo("manager");
            assertThat(po.getCreatedBy()).isEqualTo("officer");
            assertThat(po.getEditors()).containsExactly("manager");
        }

        @Test
        void everyEditorIsKeptNotOnlyTheLastOneAndAnEmptyEditCounts() {
            PurchaseOrder po = purchaseOrder(1, PurchaseOrderStatus.DRAFT, "officer", List.of(item(1, 5, 0, "2.00")));
            givenPo(po);

            authenticate("Manager", "MANAGER");
            service.update(1L, new UpdatePurchaseOrderRequest(null, null, "rush order", null));
            authenticate("officer2", "PROCUREMENT_OFFICER");
            service.update(1L, new UpdatePurchaseOrderRequest(null, null, null, null)); // PUT {}

            assertThat(po.getLastModifiedBy()).isEqualTo("officer2");
            assertThat(po.getEditors()).containsExactlyInAnyOrder("manager", "officer2");
        }

        @Test
        void aRefusedEditIsNotRecorded() {
            PurchaseOrder po = purchaseOrder(1, PurchaseOrderStatus.PENDING_APPROVAL, "officer", List.of(item(1, 5, 0, "2.00")));
            givenPo(po);
            authenticate("manager", "MANAGER");
            assertThatThrownBy(() -> service.update(1L, new UpdatePurchaseOrderRequest(null, null, "x", null)))
                    .isInstanceOf(ConflictException.class);
            assertThat(po.getEditors()).isEmpty();
        }
    }

    @Nested
    class Workflow {

        @Test
        void submitMovesDraftToPendingApprovalRecordsTheSubmitterAndPublishes() {
            PurchaseOrder po = purchaseOrder(1, PurchaseOrderStatus.DRAFT, "officer", List.of(item(1, 5, 0, "2.00")));
            givenPo(po);
            authenticate("officer2", "PROCUREMENT_OFFICER");
            assertThat(service.submit(1L).status()).isEqualTo(PurchaseOrderStatus.PENDING_APPROVAL);
            assertThat(po.getSubmittedBy()).isEqualTo("officer2");
            assertThat(po.getEditors()).containsExactly("officer2");
            verify(events).publish(any(PurchaseOrder.class));
        }

        @Test
        void invalidTransitionIs409AndNotPublished() {
            givenPo(purchaseOrder(1, PurchaseOrderStatus.APPROVED, "officer", List.of(item(1, 5, 0, "2.00"))));
            assertThatThrownBy(() -> service.submit(1L)).isInstanceOf(ConflictException.class);
            assertThatThrownBy(() -> service.approve(1L)).isInstanceOf(ConflictException.class);
            verifyNoInteractions(events);
        }

        @Test
        void unknownPoIs404() {
            when(repository.findByIdForUpdate(99L)).thenReturn(Optional.empty());
            assertThatThrownBy(() -> service.send(99L)).isInstanceOf(ResourceNotFoundException.class);
        }

        @Test
        void sendRequiresApproval() {
            givenPo(purchaseOrder(1, PurchaseOrderStatus.PENDING_APPROVAL, "officer", List.of(item(1, 5, 0, "2.00"))));
            assertThatThrownBy(() -> service.send(1L)).isInstanceOf(ConflictException.class);
        }

        @Test
        void cancelAllowedBeforeReceiptOnly() {
            givenPo(purchaseOrder(1, PurchaseOrderStatus.SENT, "officer", List.of(item(1, 5, 0, "2.00"))));
            givenPo(purchaseOrder(2, PurchaseOrderStatus.PARTIALLY_RECEIVED, "officer", List.of(item(1, 5, 1, "2.00"))));
            givenPo(purchaseOrder(3, PurchaseOrderStatus.CANCELLED, "officer", List.of(item(1, 5, 0, "2.00"))));
            assertThat(service.cancel(1L).status()).isEqualTo(PurchaseOrderStatus.CANCELLED);
            assertThatThrownBy(() -> service.cancel(2L)).isInstanceOf(ConflictException.class);
            assertThatThrownBy(() -> service.cancel(3L)).isInstanceOf(ConflictException.class);
        }
    }

    @Nested
    class SegregationOfDuties {

        private PurchaseOrder pending(String createdBy, String lastModifiedBy, String submittedBy) {
            PurchaseOrder po = purchaseOrder(1, PurchaseOrderStatus.PENDING_APPROVAL, createdBy,
                    List.of(item(1, 5, 0, "2.00")));
            po.setLastModifiedBy(lastModifiedBy);
            po.setSubmittedBy(submittedBy);
            givenPo(po);
            return po;
        }

        private void assertApprovalRefused(String expectedMessage) {
            assertThatThrownBy(() -> service.approve(1L)).isInstanceOf(ForbiddenException.class)
                    .hasMessageContaining("Segregation of duties")
                    .hasMessageContaining(expectedMessage);
            verify(repository, never()).saveAndFlush(any());
            verifyNoInteractions(events);
        }

        @Test
        void creatorCannotApproveOwnPo() {
            pending("boss", null, "officer");
            authenticate("boss", "MANAGER");
            assertApprovalRefused("boss created purchase order PO-20261116-0001");
        }

        @Test
        void identitiesAreComparedIgnoringCase() {
            pending("Boss", null, "officer");
            authenticate("boss", "MANAGER");
            assertApprovalRefused("created");
        }

        @Test
        void lastEditorCannotApprove() {
            pending("officer", "Manager", "officer");
            authenticate("manager", "MANAGER");
            assertApprovalRefused("manager edited purchase order");
        }

        @Test
        void submitterCannotApprove() {
            pending("officer", null, "MANAGER");
            authenticate("manager", "MANAGER");
            assertApprovalRefused("manager submitted purchase order");
        }

        @Test
        void editorOfAnAutoGeneratedPoCountsAsItsAuthor() {
            PurchaseOrder po = pending("system", "manager", "officer");
            po.setAutoGenerated(true);
            authenticate("manager", "MANAGER");
            assertApprovalRefused("edited");
        }

        @Test
        void submitterOfAnAutoGeneratedPoCountsAsItsAuthor() {
            PurchaseOrder po = pending("system", null, "manager");
            po.setAutoGenerated(true);
            authenticate("manager", "MANAGER");
            assertApprovalRefused("submitted");
        }

        @Test
        void anotherManagerApprovesAnAutoGeneratedPo() {
            PurchaseOrder po = pending("system", "officer", "officer");
            po.setAutoGenerated(true);
            authenticate("manager", "MANAGER");
            PurchaseOrderResponse approved = service.approve(1L);
            assertThat(approved.status()).isEqualTo(PurchaseOrderStatus.APPROVED);
            assertThat(approved.approvedBy()).isEqualTo("manager");
            verify(events).publish(po);
        }

        @Test
        void adminMayApproveAPoTheyCreatedEditedAndSubmitted() {
            pending("admin", "admin", "admin");
            authenticate("admin", "ADMIN");
            PurchaseOrderResponse po = service.approve(1L);
            assertThat(po.status()).isEqualTo(PurchaseOrderStatus.APPROVED);
            assertThat(po.approvedBy()).isEqualTo("admin");
        }

        @Test
        void anotherManagerApproves() {
            pending("officer", "officer", "officer");
            authenticate("manager", "MANAGER");
            assertThat(service.approve(1L).approvedBy()).isEqualTo("manager");
        }

        @Test
        void poWithoutRecordedEditorOrSubmitterIsJudgedOnItsCreator() {
            pending("officer", null, null); // rows from before the columns existed
            authenticate("manager", "MANAGER");
            assertThat(service.approve(1L).status()).isEqualTo(PurchaseOrderStatus.APPROVED);
        }

        @Test
        void managerCannotRewriteSomeoneElsesDraftSubmitAndApproveIt() {
            PurchaseOrder po = purchaseOrder(1, PurchaseOrderStatus.DRAFT, "procurement", List.of(item(1, 1, 0, "2.75")));
            givenPo(po);
            when(catalog.requireProduct(1L)).thenReturn(new ProductDto(1L, "Milk", new BigDecimal("2.75"), "SUP-1001", null));
            authenticate("manager", "MANAGER");

            service.update(1L, new UpdatePurchaseOrderRequest(null, null, null,
                    List.of(new PurchaseOrderItemRequest(1L, 500, new BigDecimal("999.99")))));
            service.submit(1L);
            assertThatThrownBy(() -> service.approve(1L)).isInstanceOf(ForbiddenException.class)
                    .hasMessageContaining("manager edited purchase order");
            assertThat(po.getStatus()).isEqualTo(PurchaseOrderStatus.PENDING_APPROVAL);

            authenticate("manager2", "MANAGER");
            assertThat(service.approve(1L).approvedBy()).isEqualTo("manager2");
        }

        // ---- R-SEC8: every editor counts, not only the last one (through update(), not setters)

        private PurchaseOrder draft(String createdBy) {
            PurchaseOrder po = purchaseOrder(1, PurchaseOrderStatus.DRAFT, createdBy, List.of(item(1, 1, 0, "2.75")));
            givenPo(po);
            return po;
        }

        private void editAs(String username, String role, UpdatePurchaseOrderRequest request) {
            authenticate(username, role);
            service.update(1L, request);
        }

        private void submitAs(String username, String role) {
            authenticate(username, role);
            service.submit(1L);
        }

        private UpdatePurchaseOrderRequest rewritePrices() {
            when(catalog.requireProduct(1L)).thenReturn(new ProductDto(1L, "Milk", new BigDecimal("2.75"), "SUP-1001", null));
            return new UpdatePurchaseOrderRequest(null, null, null,
                    List.of(new PurchaseOrderItemRequest(1L, 500, new BigDecimal("999.99"))));
        }

        private static UpdatePurchaseOrderRequest notesOnly(String notes) {
            return new UpdatePurchaseOrderRequest(null, null, notes, null);
        }

        private void assertRefusedAfterWorkflow(PurchaseOrder po, String expectedMessage) {
            assertThatThrownBy(() -> service.approve(1L)).isInstanceOf(ForbiddenException.class)
                    .hasMessageContaining("Segregation of duties")
                    .hasMessageContaining(expectedMessage);
            assertThat(po.getStatus()).isEqualTo(PurchaseOrderStatus.PENDING_APPROVAL);
            assertThat(po.getApprovedBy()).isNull();
        }

        @Test
        void earlierEditorIsRefusedAfterAnotherUserEditsTheNotesAndSubmits() {
            PurchaseOrder po = draft("procurement");
            editAs("manager", "MANAGER", rewritePrices());
            editAs("procurement", "PROCUREMENT_OFFICER", notesOnly("checked"));
            submitAs("procurement", "PROCUREMENT_OFFICER");

            assertThat(po.getLastModifiedBy()).isEqualTo("procurement"); // the manager is no longer the last editor
            assertThat(po.getTotalAmount()).isEqualTo(new BigDecimal("499995.00"));
            authenticate("manager", "MANAGER");
            assertRefusedAfterWorkflow(po, "manager edited purchase order PO-20261116-0001");

            authenticate("manager2", "MANAGER"); // someone who never touched it may approve
            assertThat(service.approve(1L).approvedBy()).isEqualTo("manager2");
        }

        @Test
        void earlierEditorIsRefusedAfterAnotherUserSendsAnEmptyEdit() {
            PurchaseOrder po = draft("procurement");
            editAs("manager", "MANAGER", rewritePrices());
            editAs("procurement", "PROCUREMENT_OFFICER", new UpdatePurchaseOrderRequest(null, null, null, null));
            submitAs("procurement", "PROCUREMENT_OFFICER");

            authenticate("manager", "MANAGER");
            assertRefusedAfterWorkflow(po, "manager edited purchase order");
        }

        @Test
        void editorsAreMatchedIgnoringCase() {
            PurchaseOrder po = draft("procurement");
            editAs("Manager", "MANAGER", rewritePrices());
            editAs("procurement", "PROCUREMENT_OFFICER", notesOnly("checked"));
            submitAs("procurement", "PROCUREMENT_OFFICER");

            assertThat(po.getEditors()).containsExactlyInAnyOrder("manager", "procurement");
            authenticate("MANAGER", "MANAGER");
            assertRefusedAfterWorkflow(po, "MANAGER edited purchase order");
        }

        @Test
        void earlierEditorOfAnAutoGeneratedPoIsRefused() {
            PurchaseOrder po = draft("system");
            po.setAutoGenerated(true);
            editAs("manager", "MANAGER", rewritePrices());
            editAs("officer", "PROCUREMENT_OFFICER", notesOnly("checked"));
            submitAs("officer", "PROCUREMENT_OFFICER");

            authenticate("manager", "MANAGER");
            assertRefusedAfterWorkflow(po, "manager edited purchase order");
        }

        @Test
        void submitterWhoAlsoEditedEarlierIsRefused() {
            PurchaseOrder po = draft("procurement");
            editAs("manager", "MANAGER", notesOnly("first pass"));
            editAs("procurement", "PROCUREMENT_OFFICER", notesOnly("second pass"));
            submitAs("manager", "MANAGER");

            authenticate("manager", "MANAGER");
            assertRefusedAfterWorkflow(po, "manager submitted purchase order");
        }

        @Test
        void administratorWhoEditedMayStillApprove() {
            PurchaseOrder po = draft("procurement");
            editAs("admin", "ADMIN", rewritePrices());
            editAs("procurement", "PROCUREMENT_OFFICER", notesOnly("checked"));
            submitAs("procurement", "PROCUREMENT_OFFICER");

            authenticate("admin", "ADMIN");
            PurchaseOrderResponse approved = service.approve(1L);
            assertThat(approved.status()).isEqualTo(PurchaseOrderStatus.APPROVED);
            assertThat(approved.approvedBy()).isEqualTo("admin");
            assertThat(po.getEditors()).contains("admin");
        }

        @Test
        void recordedAuthorIsRefusedEvenWhenNoColumnNamesThem() {
            // e.g. an editor recorded before a later edit overwrote lastModifiedBy
            PurchaseOrder po = pending("officer", "officer2", "officer2");
            po.recordEditor("Manager");
            authenticate("manager", "MANAGER");
            assertApprovalRefused("manager edited purchase order");
        }
    }

    @Nested
    class Receive {

        private PurchaseOrder po;

        @BeforeEach
        void sentPo() {
            po = purchaseOrder(1, PurchaseOrderStatus.SENT, "officer",
                    List.of(item(1, 10, 0, "2.00"), item(2, 5, 0, "1.00")));
            givenPo(po);
            authenticate("warehouse", "WAREHOUSE_STAFF");
        }

        private ReceiveRequest receive(ReceiveItemRequest... items) {
            return new ReceiveRequest(List.of(items));
        }

        @Test
        @SuppressWarnings("unchecked")
        void partialReceiptRestocksAndMovesToPartiallyReceived() {
            PurchaseOrderResponse result = service.receive(1L, receive(new ReceiveItemRequest(1L, 4),
                    new ReceiveItemRequest(1L, 2)));

            ArgumentCaptor<List<StockLine>> lines = ArgumentCaptor.forClass(List.class);
            verify(restocker).restockAll(eq("PO-20261116-0001"), lines.capture());
            assertThat(lines.getValue()).containsExactly(new StockLine(1L, 6));
            assertThat(result.status()).isEqualTo(PurchaseOrderStatus.PARTIALLY_RECEIVED);
            assertThat(result.items().get(0).receivedQuantity()).isEqualTo(6);
            verify(events).publish(po);
        }

        @Test
        void receivingTheRemainderCompletesThePo() {
            po.getItems().get(0).setReceivedQuantity(6);
            po.setStatus(PurchaseOrderStatus.PARTIALLY_RECEIVED);
            PurchaseOrderResponse result = service.receive(1L, receive(new ReceiveItemRequest(1L, 4),
                    new ReceiveItemRequest(2L, 5)));
            assertThat(result.status()).isEqualTo(PurchaseOrderStatus.RECEIVED);
        }

        @Test
        void moreThanRemainingIs400AndNothingRestocked() {
            po.getItems().get(0).setReceivedQuantity(8);
            assertThatThrownBy(() -> service.receive(1L, receive(new ReceiveItemRequest(1L, 3))))
                    .isInstanceOf(BadRequestException.class).hasMessageContaining("only 2 remaining");
            verifyNoInteractions(restocker);
        }

        @Test
        void duplicatesAreSummedBeforeTheRemainingCheck() {
            assertThatThrownBy(() -> service.receive(1L, receive(new ReceiveItemRequest(2L, 3),
                    new ReceiveItemRequest(2L, 3))))
                    .isInstanceOf(BadRequestException.class);
            verifyNoInteractions(restocker);
        }

        @Test
        void productNotOnPoIs400() {
            assertThatThrownBy(() -> service.receive(1L, receive(new ReceiveItemRequest(99L, 1))))
                    .isInstanceOf(BadRequestException.class);
            verifyNoInteractions(restocker);
        }

        @Test
        void wrongStatusIs409() {
            po.setStatus(PurchaseOrderStatus.APPROVED);
            assertThatThrownBy(() -> service.receive(1L, receive(new ReceiveItemRequest(1L, 1))))
                    .isInstanceOf(ConflictException.class);
            verifyNoInteractions(restocker);
        }

        @Test
        void failedRestockLeavesThePoUnchanged() {
            doThrow(new ConflictException("over capacity")).when(restocker).restockAll(anyString(), anyList());

            assertThatThrownBy(() -> service.receive(1L, receive(new ReceiveItemRequest(1L, 4),
                    new ReceiveItemRequest(2L, 5))))
                    .isInstanceOf(ConflictException.class);

            assertThat(po.getStatus()).isEqualTo(PurchaseOrderStatus.SENT);
            assertThat(po.getItems()).allMatch(i -> i.getReceivedQuantity() == 0);
            verify(repository, never()).saveAndFlush(any());
            verifyNoInteractions(events);
        }

        @Test
        void rollbackAfterRestockingVoidsTheWholeAttempt() {
            RestockAttempt attempt = new RestockAttempt(po.getPoNumber(), "key", List.of(new StockLine(1L, 4)));
            when(restocker.restockAll(eq(po.getPoNumber()), anyList())).thenReturn(attempt);
            TransactionSynchronizationManager.initSynchronization();
            try {
                service.receive(1L, receive(new ReceiveItemRequest(1L, 4)));
                verify(restocker, never()).voidAll(any());

                TransactionSynchronizationManager.getSynchronizations()
                        .forEach(s -> s.afterCompletion(TransactionSynchronization.STATUS_ROLLED_BACK));

                verify(restocker).voidAll(attempt);
            } finally {
                TransactionSynchronizationManager.clearSynchronization();
            }
        }

        @Test
        void committedReceiptIsNotVoided() {
            when(restocker.restockAll(eq(po.getPoNumber()), anyList()))
                    .thenReturn(new RestockAttempt(po.getPoNumber(), "key", List.of(new StockLine(1L, 4))));
            TransactionSynchronizationManager.initSynchronization();
            try {
                service.receive(1L, receive(new ReceiveItemRequest(1L, 4)));
                TransactionSynchronizationManager.getSynchronizations()
                        .forEach(s -> s.afterCompletion(TransactionSynchronization.STATUS_COMMITTED));
                verify(restocker, never()).voidAll(any());
            } finally {
                TransactionSynchronizationManager.clearSynchronization();
            }
        }
    }

    @Nested
    class Summary {

        @Test
        void countsEveryStatusAndReportsTheValueStillToBeReceived() {
            when(repository.countByStatus(null)).thenReturn(List.of(
                    new Object[] {PurchaseOrderStatus.SENT, 2L}, new Object[] {PurchaseOrderStatus.PARTIALLY_RECEIVED, 1L}));
            when(repository.sumOpenValue(PurchaseOrderStatus.OPEN_VALUE, null)).thenReturn(new BigDecimal("10"));

            PurchaseOrderSummary summary = service.summary();

            assertThat(summary.total()).isEqualTo(3);
            assertThat(summary.countsByStatus()).hasSize(PurchaseOrderStatus.values().length)
                    .containsEntry("SENT", 2L).containsEntry("PARTIALLY_RECEIVED", 1L).containsEntry("DRAFT", 0L);
            assertThat(summary.openValue()).isEqualTo(new BigDecimal("10.00"));
        }

        @Test
        void openValueOnlyCountsApprovedSentAndPartiallyReceivedOrders() {
            assertThat(PurchaseOrderStatus.OPEN_VALUE).containsExactlyInAnyOrder(PurchaseOrderStatus.APPROVED,
                    PurchaseOrderStatus.SENT, PurchaseOrderStatus.PARTIALLY_RECEIVED);
        }

        @Test
        void linkedSupplierSummaryIsRestrictedToItsOwnPurchaseOrders() {
            authenticateSupplier("acme-login", "SUP-1001");
            when(repository.countByStatus("SUP-1001")).thenReturn(List.<Object[]>of(
                    new Object[] {PurchaseOrderStatus.SENT, 1L}));
            when(repository.sumOpenValue(PurchaseOrderStatus.OPEN_VALUE, "SUP-1001")).thenReturn(new BigDecimal("2.5"));

            PurchaseOrderSummary summary = service.summary();

            assertThat(summary.total()).isEqualTo(1);
            assertThat(summary.openValue()).isEqualTo(new BigDecimal("2.50"));
        }
    }

    @Test
    void openCountCountsOpenPurchaseOrdersContainingTheProduct() {
        when(repository.countOpenOrdersForProduct(5L, PurchaseOrderStatus.CLOSED)).thenReturn(2L);
        assertThat(service.countOpenOrdersForProduct(5L)).isEqualTo(new OpenPurchaseOrderCount(5L, 2));
    }

    @Nested
    class SupplierScoping {

        @BeforeEach
        void linkedSupplier() {
            authenticateSupplier("acme-login", "SUP-1001");
        }

        @Test
        void supplierCannotReadAnotherSuppliersPo() {
            PurchaseOrder other = purchaseOrder(5, PurchaseOrderStatus.SENT, "officer", List.of(item(1, 1, 0, "1.00")));
            other.setSupplierId("SUP-2002");
            givenPo(other);
            assertThatThrownBy(() -> service.get(5L)).isInstanceOf(ResourceNotFoundException.class);
        }

        @Test
        void supplierReadsOwnPo() {
            givenPo(purchaseOrder(5, PurchaseOrderStatus.SENT, "officer", List.of(item(1, 1, 0, "1.00"))));
            assertThat(service.get(5L).supplierId()).isEqualTo("SUP-1001");
        }

        @Test
        void supplierIdsAreComparedIgnoringCaseLikeTheDatabaseFilter() {
            authenticateSupplier("acme-login", "sup-1001");
            givenPo(purchaseOrder(5, PurchaseOrderStatus.SENT, "officer", List.of(item(1, 1, 0, "1.00"))));
            assertThat(service.get(5L).supplierId()).isEqualTo("SUP-1001");

            when(repository.findAll(any(Specification.class), any(Pageable.class))).thenReturn(Page.empty());
            service.list(null, "SUP-1001", PageRequest.of(0, 20));
            assertThat(supplierFilterOf(listedSpecification())).isEqualTo("sup-1001");
        }

        @Test
        void supplierCannotListOtherSuppliers() {
            assertThatThrownBy(() -> service.list(null, "SUP-2002", PageRequest.of(0, 20)))
                    .isInstanceOf(ForbiddenException.class);
            verify(repository, never()).findAll(any(Specification.class), any(Pageable.class));
        }

        @Test
        void supplierListIsPinnedToOwnId() {
            when(repository.findAll(any(Specification.class), any(Pageable.class))).thenReturn(Page.empty());
            assertThat(service.list(null, null, PageRequest.of(0, 20))).isEmpty();
            assertThat(supplierFilterOf(listedSpecification())).isEqualTo("SUP-1001");
        }

        @Test
        void staffListIsNotRestricted() {
            authenticate("finance", "FINANCE", "SUPPLIER");
            when(repository.findAll(any(Specification.class), any(Pageable.class))).thenReturn(Page.empty());
            service.list(null, null, PageRequest.of(0, 20));
            assertThat(supplierFilterOf(listedSpecification())).isNull();
        }
    }

    @Nested
    class UnlinkedSupplier {

        @BeforeEach
        void unlinkedSupplierAccount() {
            // username shaped like a supplier id, but no administrator linked the account to a supplier
            authenticateSupplier("SUP-1001", null);
        }

        @Test
        void seesNoPurchaseOrders() {
            Page<PurchaseOrderResponse> page = service.list(null, null, PageRequest.of(0, 20));
            assertThat(page.getContent()).isEmpty();
            assertThat(page.getTotalElements()).isZero();
            verifyNoInteractions(repository);
        }

        @Test
        void cannotAskForASuppliersPurchaseOrders() {
            assertThatThrownBy(() -> service.list(null, "SUP-1001", PageRequest.of(0, 20)))
                    .isInstanceOf(ForbiddenException.class);
            verifyNoInteractions(repository);
        }

        @Test
        void cannotReadAnyPurchaseOrderById() {
            givenPo(purchaseOrder(5, PurchaseOrderStatus.SENT, "officer", List.of(item(1, 1, 0, "1.00"))));
            assertThatThrownBy(() -> service.get(5L)).isInstanceOf(ResourceNotFoundException.class);
            verify(repository, never()).findWithItemsById(any());
        }

        @Test
        void summaryIsEmpty() {
            PurchaseOrderSummary summary = service.summary();
            assertThat(summary.total()).isZero();
            assertThat(summary.countsByStatus()).hasSize(PurchaseOrderStatus.values().length).allSatisfy((s, n) ->
                    assertThat(n).isZero());
            assertThat(summary.openValue()).isEqualTo(new BigDecimal("0.00"));
            verify(repository, never()).countByStatus(any());
            verify(repository, never()).sumOpenValue(any(), any());
        }
    }
}
