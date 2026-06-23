package com.qleex.inventory.enums

/**
 * Kind of a stock-ledger movement. Stored as TEXT (CHECK-constrained) — `@Enumerated(STRING)`.
 * - RECEIPT     — приёмка/закуп: + stock, may set/blend unit cost.
 * - CONSUMPTION — auto-written when a completed booking deducts a service's BOM materials (− stock).
 * - ADJUSTMENT  — manual stock correction / инвентаризация to an absolute value (± stock).
 * - SALE        — retail product sale to a client (− stock); the revenue is in `retail_sales`.
 */
enum class StockMovementType { RECEIPT, CONSUMPTION, ADJUSTMENT, SALE }
