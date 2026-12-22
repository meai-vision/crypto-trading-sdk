package com.meaivision.trading.binance.spot;

import com.meaivision.trading.base.spot.model.ApiCredentials;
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
 * The round trip on Binance's test network, with its play money. It places orders, so it runs only
 * when the keys of a test account are in the environment. It cannot reach the real market.
 */
@EnabledIfEnvironmentVariable(named = "BINANCE_TESTNET_API_KEY", matches = ".+")
class BinanceTestnetTest {

  @Test
  void aRoundTripOnTheTestNetwork() throws IOException, InterruptedException {
    ApiCredentials keys =
        new ApiCredentials(
            System.getenv("BINANCE_TESTNET_API_KEY"),
            System.getenv("BINANCE_TESTNET_SECRET_KEY"),
            null);
    Instrument instrument = new Instrument("BTC", "USDT");
    try (BinanceSpotExchange exchange = BinanceSpotExchange.open(Environment.TEST, keys)) {
      new BinanceRoundTrip(exchange, instrument, System.out::println).run(lastPrice());
    }
  }

  private static BigDecimal lastPrice() throws IOException, InterruptedException {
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
