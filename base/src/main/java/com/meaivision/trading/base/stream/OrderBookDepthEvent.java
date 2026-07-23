package com.meaivision.trading.base.stream;

import lombok.Builder;
import lombok.Value;

/**
 * Partial order-book depth snapshot (top-N bid/ask levels) from a {@code depth<levels>@<speed>ms}
 * WebSocket stream. Unlike {@link BookTickerEvent} (best bid/ask only), this carries multiple price
 * levels so callers can compute order-book imbalance / liquidity-shape features.
 *
 * <p>{@code bidPrices}/{@code bidQuantities} and {@code askPrices}/{@code askQuantities} are
 * parallel arrays, best price first (index 0 = best bid / best ask), same length as the number of
 * levels requested at subscription time (Binance may return fewer if the book is thin).
 */
@Value
@Builder
public class OrderBookDepthEvent {
  long eventTimeMs;
  long receivedNanos;
  String symbol;
  long lastUpdateId;
  double[] bidPrices;
  double[] bidQuantities;
  double[] askPrices;
  double[] askQuantities;
}
