package com.example.springapp.service;

import com.example.common.web.BadRequestException;
import com.example.common.web.ResourceNotFoundException;
import com.example.springapp.dto.SalesRateResponse;
import com.example.springapp.models.TransactionType;
import com.example.springapp.repositories.InventoryRepository;
import com.example.springapp.repositories.QuantityTotal;
import com.example.springapp.repositories.StockTransactionRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class StockTransactionServiceTest {

    private static final List<TransactionType> RATE_TYPES = List.of(TransactionType.SALE, TransactionType.RETURNED);

    @Mock
    StockTransactionRepository transactionRepository;
    @Mock
    InventoryRepository inventoryRepository;

    StockTransactionService service;

    @BeforeEach
    void setUp() {
        service = new StockTransactionService(transactionRepository, inventoryRepository);
    }

    private static QuantityTotal total(long productId, TransactionType type, long quantity) {
        return new QuantityTotal(productId, type, quantity);
    }

    @Test
    void salesRateIsSalesMinusReturnsPerDay() {
        when(inventoryRepository.existsByProductId(1L)).thenReturn(true);
        when(transactionRepository.sumQuantitiesByProductAndType(eq(List.of(1L)), eq(RATE_TYPES), any()))
                .thenReturn(List.of(total(1L, TransactionType.SALE, -70), total(1L, TransactionType.RETURNED, 10)));

        SalesRateResponse rate = service.getSalesRate(1L, 30);

        assertThat(rate.productId()).isEqualTo(1L);
        assertThat(rate.totalSold()).isEqualTo(60);
        assertThat(rate.days()).isEqualTo(30);
        assertThat(rate.dailySalesRate()).isEqualTo(2.0);
    }

    @Test
    void salesRateNeverGoesNegative() {
        when(inventoryRepository.existsByProductId(1L)).thenReturn(true);
        when(transactionRepository.sumQuantitiesByProductAndType(eq(List.of(1L)), eq(RATE_TYPES), any()))
                .thenReturn(List.of(total(1L, TransactionType.RETURNED, 5)));

        assertThat(service.getSalesRate(1L, 7).totalSold()).isZero();
    }

    @Test
    void salesRateLooksBackTheRequestedNumberOfDays() {
        when(inventoryRepository.existsByProductId(1L)).thenReturn(true);
        when(transactionRepository.sumQuantitiesByProductAndType(any(), any(), any())).thenReturn(List.of());
        LocalDateTime before = LocalDateTime.now().minusDays(7);

        assertThat(service.getSalesRate(1L, 7).dailySalesRate()).isZero();

        verify(transactionRepository).sumQuantitiesByProductAndType(eq(List.of(1L)), eq(RATE_TYPES),
                argThat(since -> !since.isBefore(before) && since.isBefore(LocalDateTime.now().minusDays(6))));
    }

    @Test
    void unknownProductIs404() {
        assertThatThrownBy(() -> service.getSalesRate(2L, 30)).isInstanceOf(ResourceNotFoundException.class);
        assertThatThrownBy(() -> service.getTransactions(2L, 0, 20)).isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    void batchRatesComeFromOneGroupedQueryWithTheSingleEndpointsMaths() {
        // duplicates are queried once
        when(transactionRepository.sumQuantitiesByProductAndType(eq(List.of(3L, 1L, 2L, 4L)), eq(RATE_TYPES), any()))
                .thenReturn(List.of(
                        total(1L, TransactionType.SALE, -70), total(1L, TransactionType.RETURNED, 10),
                        total(2L, TransactionType.RETURNED, 4),
                        total(3L, TransactionType.SALE, -1)));

        List<SalesRateResponse> rates = service.getSalesRates(List.of(3L, 1L, 2L, 1L, 4L), 30);

        // one entry per distinct id, in request order; product 4 has no sales in the window
        assertThat(rates).extracting(SalesRateResponse::productId).containsExactly(3L, 1L, 2L, 4L);
        assertThat(rates.get(0)).isEqualTo(new SalesRateResponse(3L, 30, 1, 0.0333));
        assertThat(rates.get(1)).isEqualTo(new SalesRateResponse(1L, 30, 60, 2.0));
        assertThat(rates.get(2)).isEqualTo(new SalesRateResponse(2L, 30, 0, 0.0));
        assertThat(rates.get(3)).isEqualTo(new SalesRateResponse(4L, 30, 0, 0.0));
        verify(transactionRepository, times(1)).sumQuantitiesByProductAndType(any(), any(), any());
        verifyNoInteractions(inventoryRepository);
    }

    @Test
    void batchAndSingleEndpointAgree() {
        when(inventoryRepository.existsByProductId(1L)).thenReturn(true);
        when(transactionRepository.sumQuantitiesByProductAndType(any(), eq(RATE_TYPES), any()))
                .thenReturn(List.of(total(1L, TransactionType.SALE, -9), total(1L, TransactionType.RETURNED, 2)));

        assertThat(service.getSalesRates(List.of(1L), 14)).containsExactly(service.getSalesRate(1L, 14));
    }

    @Test
    void anEmptyBatchMakesNoQuery() {
        assertThat(service.getSalesRates(List.of(), 30)).isEmpty();
        verifyNoInteractions(transactionRepository);
    }

    @Test
    void invalidTransactionPagingIs400BeforeAnyLookup() {
        assertThatThrownBy(() -> service.getTransactions(1L, -1, 20)).isInstanceOf(BadRequestException.class);
        assertThatThrownBy(() -> service.getTransactions(1L, 0, 0)).isInstanceOf(BadRequestException.class);
        assertThatThrownBy(() -> service.getTransactions(1L, 0, 501)).isInstanceOf(BadRequestException.class);
        assertThatThrownBy(() -> service.getTransactions(1L, Integer.MAX_VALUE, 2))
                .isInstanceOf(BadRequestException.class);
        verifyNoInteractions(inventoryRepository, transactionRepository);
    }
}
