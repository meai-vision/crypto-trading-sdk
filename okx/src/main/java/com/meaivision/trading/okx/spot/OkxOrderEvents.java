package com.meaivision.trading.okx.spot;

import static com.meaivision.trading.base.util.JsonFields.optional;
import static com.meaivision.trading.base.util.JsonFields.text;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.meaivision.trading.base.spot.StreamedOrderEvents;
import com.meaivision.trading.base.spot.exception.SpotException;
import com.meaivision.trading.base.spot.model.Instrument;
import com.meaivision.trading.base.spot.model.Order;
import com.meaivision.trading.base.spot.model.OrderEvent;
import com.meaivision.trading.base.transport.http.ServerClock;
import com.meaivision.trading.base.transport.stream.Scheduler;
import com.meaivision.trading.base.transport.stream.StreamConnection;
import com.meaivision.trading.base.transport.stream.StreamConnector;
import com.meaivision.trading.base.util.JsonUtils;
import java.math.BigDecimal;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * The account's events from OKX's private stream: log in, then ask for spot orders. A conditional
 * order shows here only once it has triggered and become an ordinary one.
 */
final class OkxOrderEvents extends StreamedOrderEvents {

  /** OKX closes a connection that is silent for 30 seconds. */
  private static final Heartbeat PING = new Heartbeat("ping", Duration.ofSeconds(20));

  private static final String PONG = "pong";

  /** OKX announces that it will close the connection for its own upgrade. */
  private static final String CLOSING_SOON = "64008";

  private final OkxSigner signer;
  private final OkxErrorMapper errors;
  private final ServerClock serverClock;
  private final OkxInstruments instruments;
  private final OkxAlgoOrders algos;

  private StreamConnection connection;

  OkxOrderEvents(
      StreamConnector connector,
      Scheduler scheduler,
      OkxSigner signer,
      OkxErrorMapper errors,
      ServerClock serverClock,
      OkxInstruments instruments,
      OkxAlgoOrders algos) {
    super(connector, scheduler);
    this.signer = signer;
    this.errors = errors;
    this.serverClock = serverClock;
    this.instruments = instruments;
    this.algos = algos;
  }

  @Override
  protected boolean hasAccount() {
    return signer != null;
  }

  @Override
  protected void greet(StreamConnection fresh) {
    connection = fresh;
    send("login", List.of(signer.login(serverClock.now())));
  }

  @Override
  protected Optional<Heartbeat> heartbeat() {
    return Optional.of(PING);
  }

  @Override
  public void onMessage(String text) {
    if (PONG.equals(text)) {
      return;
    }
    JsonNode message = JsonUtils.convertToJsonTree(text);
    if (message.has("event")) {
      onNotice(message);
    } else {
      message.path("data").forEach(this::onOrder);
    }
  }

  private void send(String operation, List<?> arguments) {
    connection.send(JsonUtils.convertToJson(Map.of("op", operation, "args", arguments)));
  }

  private void onNotice(JsonNode notice) {
    String event = notice.path("event").asText();
    String code = notice.path("code").asText();
    switch (event) {
      case "login" -> {
        if ("0".equals(code)) {
          send("subscribe", List.of(Map.of("channel", "orders", "instType", OkxOrderMapper.SPOT)));
        } else {
          refused(errorOf(notice));
        }
      }
      case "subscribe" -> confirmed();
      case "error", "channel-conn-count-error" -> refused(errorOf(notice));
      case "notice" -> {
        if (CLOSING_SOON.equals(code)) {
          reconnect("OKX is about to close the connection");
        }
      }
      default -> {
        // counts of connections and the like
      }
    }
  }

  private SpotException errorOf(JsonNode notice) {
    String said = notice.path("event").asText() + ": " + notice.path("msg").asText();
    return errors.map(false, notice.path("code").asInt(), said);
  }

  private void onOrder(JsonNode pushed) {
    Instrument instrument = instruments.instrument(text(pushed, "instId"));
    Order order =
        OkxOrderMapper.order(pushed, instrument, algos.triggerOf(OkxOrderMapper.clientId(pushed)));
    deliver(new OrderEvent.OrderUpdated(order));
    if (carriesTrade(pushed)) {
      deliver(new OrderEvent.Filled(OkxAccount.fill(instrument, lastTrade(pushed), null), order));
    }
  }

  private static boolean carriesTrade(JsonNode pushed) {
    String size = optional(pushed, "fillSz");
    return !optional(pushed, "tradeId").isEmpty()
        && !size.isEmpty()
        && new BigDecimal(size).signum() > 0;
  }

  /**
   * The push names its own trade's fee {@code fillFee}; its {@code fee} is the order's total, which
   * is the same only for the first trade.
   */
  private static JsonNode lastTrade(JsonNode pushed) {
    ObjectNode trade = pushed.deepCopy();
    if (!optional(pushed, "fillFee").isEmpty()) {
      trade.put("fee", optional(pushed, "fillFee"));
      trade.put("feeCcy", optional(pushed, "fillFeeCcy"));
    } else if (!optional(pushed, "fillSz").equals(optional(pushed, "accFillSz"))) {
      throw new IllegalStateException("OKX sent no fee of a later trade: " + text(pushed, "ordId"));
    }
    return trade;
  }
}
