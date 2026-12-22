package com.meaivision.trading.whitebit.spot;

import static com.meaivision.trading.base.util.JsonFields.number;
import static com.meaivision.trading.base.util.JsonFields.optional;
import static com.meaivision.trading.base.util.JsonFields.text;

import com.fasterxml.jackson.databind.JsonNode;
import com.meaivision.trading.base.spot.Instruments;
import com.meaivision.trading.base.spot.exception.OrderRejectedException;
import com.meaivision.trading.base.spot.model.Instrument;
import com.meaivision.trading.base.spot.model.InstrumentRules;
import com.meaivision.trading.base.spot.model.TradingStatus;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** WhiteBIT lists all its markets in one answer. */
final class WhitebitInstruments implements Instruments {

  /** Rules change rarely, but a halted pair should not stay halted for a program's lifetime. */
  private static final Duration KEPT = Duration.ofMinutes(10);

  private record Listed(Map<String, InstrumentRules> byMarket, Instant until) {}

  private final WhitebitApi api;
  private final Clock clock;
  private volatile Listed listed;

  WhitebitInstruments(WhitebitApi api, Clock clock) {
    this.api = api;
    this.clock = clock;
  }

  @Override
  public InstrumentRules rules(Instrument instrument) {
    InstrumentRules rules = markets().get(WhitebitOrderMapper.market(instrument));
    if (rules == null) {
      throw new OrderRejectedException(instrument + " is not listed");
    }
    return rules;
  }

  /** Which assets a market of an event stands for. */
  Instrument instrument(String market) {
    return Optional.ofNullable(markets().get(market))
        .map(InstrumentRules::instrument)
        .orElseThrow(() -> new IllegalStateException("Unknown market " + market));
  }

  List<String> marketNames() {
    return List.copyOf(markets().keySet());
  }

  /** WhiteBIT tells its time in whole seconds. */
  @Override
  public Instant serverTime() {
    return api.publicGet(
        "/api/v4/public/time",
        answer -> Instant.ofEpochSecond(number(answer, "time").longValueExact()));
  }

  private Map<String, InstrumentRules> markets() {
    Listed known = listed;
    if (known == null || !clock.instant().isBefore(known.until())) {
      known =
          new Listed(
              api.publicGet("/api/v4/public/markets", WhitebitInstruments::parse),
              clock.instant().plus(KEPT));
      listed = known;
    }
    return known.byMarket();
  }

  private static Map<String, InstrumentRules> parse(JsonNode markets) {
    Map<String, InstrumentRules> byMarket = new LinkedHashMap<>();
    for (JsonNode market : markets) {
      if ("spot".equals(optional(market, "type"))) {
        byMarket.put(text(market, "name"), rulesOf(market));
      }
    }
    return Map.copyOf(byMarket);
  }

  private static InstrumentRules rulesOf(JsonNode market) {
    BigDecimal quantityStep = step(market, "stepSize", "stockPrec");
    return new InstrumentRules(
        new Instrument(text(market, "stock"), text(market, "money")),
        step(market, "tickSize", "moneyPrec"),
        quantityStep,
        number(market, "minAmount").max(quantityStep),
        number(market, "minTotal"),
        market.path("tradesEnabled").asBoolean() ? TradingStatus.TRADING : TradingStatus.SUSPENDED);
  }

  /** The exact step where WhiteBIT names it, otherwise the number of decimals. */
  private static BigDecimal step(JsonNode market, String stepField, String decimalsField) {
    String step = optional(market, stepField);
    return step.isEmpty() || new BigDecimal(step).signum() == 0
        ? BigDecimal.ONE.movePointLeft(number(market, decimalsField).intValueExact())
        : new BigDecimal(step).stripTrailingZeros();
  }
}
