package com.meaivision.trading.binance.stream;

import com.binance.connector.client.WebSocketStreamClient;
import com.binance.connector.client.impl.WebSocketStreamClientImpl;
import com.fasterxml.jackson.databind.JsonNode;
import com.meaivision.trading.base.stream.BookTickerEvent;
import com.meaivision.trading.base.stream.DepthUpdateEvent;
import com.meaivision.trading.base.stream.MarketDataStream;
import com.meaivision.trading.base.stream.OrderBookDepthEvent;
import com.meaivision.trading.base.stream.StreamException;
import com.meaivision.trading.base.stream.StreamSubscription;
import com.meaivision.trading.base.stream.TradeEvent;
import com.meaivision.trading.base.util.JsonUtils;
import java.util.Set;
import java.util.function.Consumer;
import lombok.extern.slf4j.Slf4j;

/**
 * Binance Spot market-data WebSocket streams.
 *
 * <p>Implementation notes:
 *
 * <ul>
 *   <li>Uses {@link WebSocketStreamClientImpl} from {@code binance-connector-java}.
 *   <li>Binance symbol names on stream URIs must be <strong>lowercase</strong> (e.g.
 *       {@code btcusdt}). We lower-case for you.
 *   <li>Trade streams: prefer {@code aggTrade} (fewer, deduplicated messages, lower CPU). Use
 *       {@link #subscribeTrade} which routes to aggTrade; if you need raw per-trade detail call
 *       {@link #subscribeRawTrade}.
 *   <li>Parsing is intentionally minimal and direct — no DTO allocation per message beyond the
 *       {@link TradeEvent}/{@link BookTickerEvent} value object.
 * </ul>
 */
@Slf4j
public class BinanceMarketDataStream implements MarketDataStream {

  private final WebSocketStreamClient streamClient;

  public BinanceMarketDataStream() {
    this(new WebSocketStreamClientImpl());
  }

  public BinanceMarketDataStream(String wsBaseUrl) {
    this(new WebSocketStreamClientImpl(wsBaseUrl));
  }

  public BinanceMarketDataStream(WebSocketStreamClient streamClient) {
    this.streamClient = streamClient;
  }

  @Override
  public StreamSubscription subscribeTrade(String symbol, Consumer<TradeEvent> handler) {
    String lower = symbol.toLowerCase();
    int id =
        streamClient.aggTradeStream(
            lower,
            data -> {
              try {
                handler.accept(parseAggTrade(data));
              } catch (Throwable t) {
                log.error("aggTrade handler failed for {}", lower, t);
              }
            });
    log.info("Subscribed to aggTrade stream symbol={} id={}", lower, id);
    return new BinanceStreamSubscription(id, streamClient);
  }

  /** Raw per-trade subscription (one event per match). Higher message rate than aggTrade. */
  public StreamSubscription subscribeRawTrade(String symbol, Consumer<TradeEvent> handler) {
    String lower = symbol.toLowerCase();
    int id =
        streamClient.tradeStream(
            lower,
            data -> {
              try {
                handler.accept(parseRawTrade(data));
              } catch (Throwable t) {
                log.error("trade handler failed for {}", lower, t);
              }
            });
    log.info("Subscribed to trade stream symbol={} id={}", lower, id);
    return new BinanceStreamSubscription(id, streamClient);
  }

  @Override
  public StreamSubscription subscribeBookTicker(
      String symbol, Consumer<BookTickerEvent> handler) {
    String lower = symbol.toLowerCase();
    int id =
        streamClient.bookTicker(
            lower,
            data -> {
              try {
                handler.accept(parseBookTicker(data));
              } catch (Throwable t) {
                log.error("bookTicker handler failed for {}", lower, t);
              }
            });
    log.info("Subscribed to bookTicker stream symbol={} id={}", lower, id);
    return new BinanceStreamSubscription(id, streamClient);
  }

  private static final Set<Integer> VALID_DEPTH_LEVELS = Set.of(5, 10, 20);
  private static final Set<Integer> VALID_DEPTH_SPEEDS_MS = Set.of(100, 1000);

  @Override
  public StreamSubscription subscribeDepth(
      String symbol, int levels, int speedMs, Consumer<OrderBookDepthEvent> handler) {
    if (!VALID_DEPTH_LEVELS.contains(levels)) {
      throw new StreamException("Invalid depth levels " + levels + " -- Binance supports 5, 10, 20");
    }
    if (!VALID_DEPTH_SPEEDS_MS.contains(speedMs)) {
      throw new StreamException("Invalid depth speedMs " + speedMs + " -- Binance supports 100, 1000");
    }
    String lower = symbol.toLowerCase();
    int id =
        streamClient.partialDepthStream(
            lower,
            levels,
            speedMs,
            data -> {
              try {
                handler.accept(parseDepth(lower, data));
              } catch (Throwable t) {
                log.error("depth handler failed for {}", lower, t);
              }
            });
    log.info(
        "Subscribed to partialDepth stream symbol={} levels={} speedMs={} id={}",
        lower, levels, speedMs, id);
    return new BinanceStreamSubscription(id, streamClient);
  }

  @Override
  public StreamSubscription subscribeDepthDiff(
      String symbol, int speedMs, Consumer<DepthUpdateEvent> handler) {
    if (!VALID_DEPTH_SPEEDS_MS.contains(speedMs)) {
      throw new StreamException("Invalid depth speedMs " + speedMs + " -- Binance supports 100, 1000");
    }
    String lower = symbol.toLowerCase();
    int id =
        streamClient.diffDepthStream(
            lower,
            speedMs,
            data -> {
              try {
                handler.accept(parseDepthUpdate(lower, data));
              } catch (Throwable t) {
                log.error("depthDiff handler failed for {}", lower, t);
              }
            });
    log.info("Subscribed to diffDepth stream symbol={} speedMs={} id={}", lower, speedMs, id);
    return new BinanceStreamSubscription(id, streamClient);
  }

  private static DepthUpdateEvent parseDepthUpdate(String symbol, String raw) {
    // {"e":"depthUpdate","E":..,"s":"BTCUSDT","U":..,"u":..,"b":[["p","q"],...],"a":[["p","q"],...]}
    JsonNode n = JsonUtils.convertToJsonTree(raw);
    JsonNode bidsNode = n.path("b");
    JsonNode asksNode = n.path("a");
    return DepthUpdateEvent.builder()
        .eventTimeMs(n.path("E").asLong())
        .receivedNanos(System.nanoTime())
        .symbol(symbol)
        .firstUpdateId(n.path("U").asLong())
        .finalUpdateId(n.path("u").asLong())
        .bidPrices(parseLevelPrices(bidsNode))
        .bidQuantities(parseLevelQuantities(bidsNode))
        .askPrices(parseLevelPrices(asksNode))
        .askQuantities(parseLevelQuantities(asksNode))
        .build();
  }

  @Override
  public void close() {
    streamClient.closeAllConnections();
  }

  private static TradeEvent parseAggTrade(String raw) {
    // {"e":"aggTrade","E":..,"s":"BTCUSDT","a":..,"p":"..","q":"..","f":..,"l":..,"T":..,"m":bool}
    JsonNode n = JsonUtils.convertToJsonTree(raw);
    return TradeEvent.builder()
        .eventTimeMs(n.path("E").asLong())
        .tradeTimeMs(n.path("T").asLong())
        .receivedNanos(System.nanoTime())
        .symbol(n.path("s").asText())
        .tradeId(n.path("a").asLong())
        .price(parseDouble(n.path("p").asText()))
        .quantity(parseDouble(n.path("q").asText()))
        .buyerIsMaker(n.path("m").asBoolean())
        .build();
  }

  private static TradeEvent parseRawTrade(String raw) {
    // {"e":"trade","E":..,"s":"..","t":..,"p":"..","q":"..","T":..,"m":bool}
    JsonNode n = JsonUtils.convertToJsonTree(raw);
    return TradeEvent.builder()
        .eventTimeMs(n.path("E").asLong())
        .tradeTimeMs(n.path("T").asLong())
        .receivedNanos(System.nanoTime())
        .symbol(n.path("s").asText())
        .tradeId(n.path("t").asLong())
        .price(parseDouble(n.path("p").asText()))
        .quantity(parseDouble(n.path("q").asText()))
        .buyerIsMaker(n.path("m").asBoolean())
        .build();
  }

  private static BookTickerEvent parseBookTicker(String raw) {
    // {"u":..,"s":"..","b":"..","B":"..","a":"..","A":".."}    (no event time on individual stream)
    JsonNode n = JsonUtils.convertToJsonTree(raw);
    return BookTickerEvent.builder()
        .eventTimeMs(System.currentTimeMillis())
        .receivedNanos(System.nanoTime())
        .symbol(n.path("s").asText())
        .bestBid(parseDouble(n.path("b").asText()))
        .bestBidQty(parseDouble(n.path("B").asText()))
        .bestAsk(parseDouble(n.path("a").asText()))
        .bestAskQty(parseDouble(n.path("A").asText()))
        .build();
  }

  private static OrderBookDepthEvent parseDepth(String symbol, String raw) {
    // {"lastUpdateId":..,"bids":[["p","q"],...],"asks":[["p","q"],...]}  (no symbol/event time in
    // the payload itself on the combined-stream-free raw partial-depth stream)
    JsonNode n = JsonUtils.convertToJsonTree(raw);
    JsonNode bidsNode = n.path("bids");
    JsonNode asksNode = n.path("asks");
    return OrderBookDepthEvent.builder()
        .eventTimeMs(System.currentTimeMillis())
        .receivedNanos(System.nanoTime())
        .symbol(symbol)
        .lastUpdateId(n.path("lastUpdateId").asLong())
        .bidPrices(parseLevelPrices(bidsNode))
        .bidQuantities(parseLevelQuantities(bidsNode))
        .askPrices(parseLevelPrices(asksNode))
        .askQuantities(parseLevelQuantities(asksNode))
        .build();
  }

  private static double[] parseLevelPrices(JsonNode levels) {
    double[] out = new double[levels.size()];
    for (int i = 0; i < levels.size(); i++) {
      out[i] = parseDouble(levels.get(i).get(0).asText());
    }
    return out;
  }

  private static double[] parseLevelQuantities(JsonNode levels) {
    double[] out = new double[levels.size()];
    for (int i = 0; i < levels.size(); i++) {
      out[i] = parseDouble(levels.get(i).get(1).asText());
    }
    return out;
  }

  private static double parseDouble(String s) {
    if (s == null || s.isEmpty()) {
      return Double.NaN;
    }
    try {
      return Double.parseDouble(s);
    } catch (NumberFormatException e) {
      throw new StreamException("Failed to parse double: " + s, e);
    }
  }
}
