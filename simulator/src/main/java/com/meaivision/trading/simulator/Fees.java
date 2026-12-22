package com.meaivision.trading.simulator;

import java.math.BigDecimal;

/**
 * The share the simulated exchange keeps of what an execution brings: coins of a buy, money of a
 * sale.
 *
 * @param maker for an order that waited in the book
 * @param taker for an order that executed at once
 */
public record Fees(BigDecimal maker, BigDecimal taker) {

  public static final Fees NONE = new Fees(BigDecimal.ZERO, BigDecimal.ZERO);

  /** 0.1% either way, the usual base rate of spot. */
  public static final Fees STANDARD = new Fees(new BigDecimal("0.001"), new BigDecimal("0.001"));
}
