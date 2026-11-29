package com.example.springapp.repositories;

import com.example.springapp.models.TransactionType;

/** Sum of the signed ledger quantities of one product and transaction type (row of a grouped query). */
public record QuantityTotal(Long productId, TransactionType transactionType, Long quantity) {
}
