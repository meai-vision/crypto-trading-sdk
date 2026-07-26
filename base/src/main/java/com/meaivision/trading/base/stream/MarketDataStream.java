package com.meaivision.trading.base.stream;

import java.util.function.Consumer;

/**
 * Real-time market-data WebSocket stream. Implementations MUST be thread-safe: subscribe / close
 * can be called from any thread, callbacks are invoked from an internal I/O thread.
 *
 * <p>Callbacks SHOULD be cheap (parse + enqueue) — long-running work must hop to a worker thread
 * to avoid backpressuring the WebSocket reader.
 */
public interface MarketDataStream extends AutoCloseable {

  /** Subscribe to per-trade (or aggregated-trade) updates for the given symbol. */
  StreamSubscription subscribeTrade(String symbol, Consumer<TradeEvent> handler);

  /** Subscribe to best-bid / best-ask snapshots for the given symbol. */
  StreamSubscription subscribeBookTicker(String symbol, Consumer<BookTickerEvent> handler);

  /**
   * Subscribe to partial order-book depth snapshots (top-{@code levels} bids/asks) for the given
   * symbol. {@code levels} and {@code speedMs} are exchange-specific valid-value sets (Binance:
   * levels in {5,10,20}, speedMs in {100,1000}) — implementations should validate and fail fast.
   */
  StreamSubscription subscribeDepth(
      String symbol, int levels, int speedMs, Consumer<OrderBookDepthEvent> handler);

  /**
   * Subscribe to raw incremental order-book diffs (full depth, not top-N) for the given symbol.
   * Callers must reconcile against a REST snapshot themselves (Binance: {@code GET /api/v3/depth})
   * to maintain a correct local book — see {@link DepthUpdateEvent} javadoc.
   */
  StreamSubscription subscribeDepthDiff(String symbol, int speedMs, Consumer<DepthUpdateEvent> handler);

  /** Close all open connections. Idempotent. */
  @Override
  void close();
}
