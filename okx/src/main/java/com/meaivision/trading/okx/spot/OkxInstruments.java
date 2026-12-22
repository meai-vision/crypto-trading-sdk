package com.meaivision.trading.okx.spot;

import static com.meaivision.trading.base.util.JsonFields.number;
import static com.meaivision.trading.base.util.JsonFields.text;

import com.fasterxml.jackson.databind.JsonNode;
import com.meaivision.trading.base.spot.Instruments;
import com.meaivision.trading.base.spot.exception.OrderRejectedException;
import com.meaivision.trading.base.spot.model.Instrument;
import com.meaivision.trading.base.spot.model.InstrumentRules;
import com.meaivision.trading.base.spot.model.TradingStatus;
import com.meaivision.trading.base.util.JsonFields;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

final class OkxInstruments implements Instruments {

  /** Rules change rarely, but a halted symbol should not stay halted for a program's lifetime. */
  private static final Duration KEPT = Duration.ofMinutes(10);

  private record Cached(InstrumentRules rules, Instant until) {}

  private final OkxApi api;
  private final Clock clock;
  private final Map<String, Cached> byId = new ConcurrentHashMap<>();

  OkxInstruments(OkxApi api, Clock clock) {
    this.api = api;
    this.clock = clock;
  }

  @Override
  public InstrumentRules rules(Instrument instrument) {
    InstrumentRules rules = rulesOf(OkxOrderMapper.instId(instrument));
    if (!rules.instrument().equals(instrument)) {
      throw new OrderRejectedException(instrument + " is not listed");
    }
    return rules;
  }

  /** Which assets an id of an event or an answer stands for. */
  Instrument instrument(String instId) {
    Cached cached = byId.get(instId);
    return cached != null ? cached.rules().instrument() : rulesOf(instId).instrument();
  }

  BigDecimal lastPrice(Instrument instrument) {
    return api.publicGet(
        "/api/v5/market/ticker",
        Map.of("instId", OkxOrderMapper.instId(instrument)),
        data -> number(data.path(0), "last"));
  }

  @Override
  public Instant serverTime() {
    return api.publicGet(
        "/api/v5/public/time", Map.of(), data -> JsonFields.time(data.path(0), "ts"));
  }

  private InstrumentRules rulesOf(String instId) {
    Cached cached = byId.get(instId);
    if (cached != null && clock.instant().isBefore(cached.until())) {
      return cached.rules();
    }
    JsonNode listed =
        api.publicGet(
            "/api/v5/public/instruments",
            Map.of("instType", OkxOrderMapper.SPOT, "instId", instId),
            data -> data.path(0));
    if (listed.isMissingNode()) {
      throw new OrderRejectedException(instId + " is not listed");
    }
    InstrumentRules rules = parse(listed);
    byId.put(instId, new Cached(rules, clock.instant().plus(KEPT)));
    return rules;
  }

  /** OKX names no smallest order value for spot, only a smallest quantity. */
  private static InstrumentRules parse(JsonNode listed) {
    return new InstrumentRules(
        new Instrument(text(listed, "baseCcy"), text(listed, "quoteCcy")),
        number(listed, "tickSz").stripTrailingZeros(),
        number(listed, "lotSz").stripTrailingZeros(),
        number(listed, "minSz").stripTrailingZeros(),
        BigDecimal.ZERO,
        "live".equals(text(listed, "state")) ? TradingStatus.TRADING : TradingStatus.SUSPENDED);
  }
}
