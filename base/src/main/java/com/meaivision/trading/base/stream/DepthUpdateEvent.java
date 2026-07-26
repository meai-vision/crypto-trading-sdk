package com.meaivision.trading.base.stream;

import lombok.Builder;
import lombok.Value;

/**
 * Raw incremental order-book diff from a {@code depth@<speed>ms} WebSocket stream (Binance
 * "diffDepthStream"). Each event carries the ABSOLUTE quantity at each changed price level (not a
 * delta) — a quantity of {@code 0} means that price level should be removed from the local book.
 *
 * <p>{@code firstUpdateId}/{@code finalUpdateId} (Binance's {@code U}/{@code u}) are what a
 * consumer uses to detect gaps and reconcile against an initial REST snapshot — see Binance's
 * "How to manage a local order book correctly" for the exact algorithm. This event is intentionally
 * just the raw wire data; reconciliation/local-book maintenance is application-layer concern, not
 * the SDK's (kept symmetric with how {@link OrderBookDepthEvent} is a thin wrapper too).
 */
@Value
@Builder
public class DepthUpdateEvent {
  long eventTimeMs;
  long receivedNanos;
  String symbol;
  long firstUpdateId;
  long finalUpdateId;
  double[] bidPrices;
  double[] bidQuantities;
  double[] askPrices;
  double[] askQuantities;
}
