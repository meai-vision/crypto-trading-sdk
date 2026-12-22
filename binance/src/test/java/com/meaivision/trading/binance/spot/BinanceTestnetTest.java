package com.meaivision.trading.binance.spot;

import com.meaivision.trading.base.spot.contract.SpotRoundTrip;
import com.meaivision.trading.base.spot.model.Environment;
import com.meaivision.trading.base.spot.model.Instrument;
import com.meaivision.trading.base.util.JsonUtils;
import java.io.IOException;
import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

/**
 * The round trip on Binance's test network, with its play money. It places orders, so keys alone do
 * not start it: {@code BINANCE_TESTNET_ORDERS=true} has to be set as well, or a plain build on a
 * machine with test keys would trade. It cannot reach the real market.
 */
@EnabledIfEnvironmentVariable(named = TestnetKeys.API_KEY, matches = ".+")
@EnabledIfEnvironmentVariable(named = "BINANCE_TESTNET_ORDERS", matches = "true")
class BinanceTestnetTest {

  @Test
  void aRoundTripOnTheTestNetwork() throws IOException, InterruptedException {
    Instrument instrument = new Instrument("BTC", "USDT");
    try (BinanceSpotExchange exchange =
        BinanceSpotExchange.open(Environment.TEST, TestnetKeys.read())) {
      new SpotRoundTrip(exchange, instrument, System.out::println).run(lastPrice());
    }
  }

  static BigDecimal lastPrice() throws IOException, InterruptedException {
    URI ticker =
        BinanceEndpoints.of(Environment.TEST).rest().resolve("/api/v3/ticker/price?symbol=BTCUSDT");
    try (HttpClient client = HttpClient.newHttpClient()) {
      String body =
          client
              .send(HttpRequest.newBuilder(ticker).build(), HttpResponse.BodyHandlers.ofString())
              .body();
      return new BigDecimal(JsonUtils.convertToJsonTree(body).path("price").asText());
    }
  }
}
