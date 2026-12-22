package com.meaivision.trading.soak;

import java.math.BigDecimal;

/**
 * @param quoteResult money received by the cycle's sales less money paid for its purchases, fees
 *     paid in the quote asset included
 */
public record CycleResult(Exit exit, BigDecimal quoteResult) {}
