package com.example.springapp.models;

/** Kind of stock movement recorded in a {@link StockTransaction}. */
public enum TransactionType {
    /** Stock record created (quantity = initial stock). */
    INITIAL,
    /** Goods received. */
    RESTOCK,
    /** Stock reserved / sold for an order. */
    SALE,
    /** Stock returned, e.g. from a cancelled order. */
    RETURNED,
    /** Manual correction to a counted value. */
    ADJUSTMENT,
    /** Written off as damaged. */
    DAMAGED
}
