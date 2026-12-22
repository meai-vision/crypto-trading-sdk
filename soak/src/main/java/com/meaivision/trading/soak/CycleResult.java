package com.meaivision.trading.soak;

import java.math.BigDecimal;

/**
 * @param quoteResult money received by the cycle's sales less money paid for its purchases, fees
 *     paid in the quote asset included, plus {@code baseLeft} at the last price
 * @param baseLeft coins bought and not sold again: a fee taken in the bought coin leaves a
 *     remainder below the quantity step
 */
public record CycleResult(Exit exit, BigDecimal quoteResult, BigDecimal baseLeft) {}
