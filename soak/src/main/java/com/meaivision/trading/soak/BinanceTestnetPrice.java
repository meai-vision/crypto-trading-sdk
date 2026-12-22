package com.meaivision.trading.soak;

import com.meaivision.trading.base.spot.exception.ExchangeUnavailableException;
import com.meaivision.trading.base.spot.model.Instrument;
import com.meaivision.trading.base.util.JsonUtils;
import java.io.IOException;
import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;

/** The last price of Binance's test network, from its public ticker. */
public final class BinanceTestnetPrice implements PriceSource {

  private static final String TICKER = "https://testnet.binance.vision/api/v3/ticker/price?symbol=";

  private final HttpClient client = HttpClient.newHttpClient();

  @Override
  public BigDecimal lastPrice(Instrument instrument) {
    HttpRequest request =
        HttpRequest.newBuilder(URI.create(TICKER + instrument.base() + instrument.quote()))
            .timeout(Duration.ofSeconds(10))
            .build();
    try {
      HttpResponse<String> answer = client.send(request, HttpResponse.BodyHandlers.ofString());
      if (answer.statusCode() != 200) {
        throw new ExchangeUnavailableException("The ticker answered " + answer.statusCode());
      }
      return new BigDecimal(JsonUtils.convertToJsonTree(answer.body()).path("price").asText());
    } catch (IOException e) {
      throw new ExchangeUnavailableException("Cannot read the ticker", e);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new ExchangeUnavailableException("Interrupted while reading the ticker", e);
    }
  }
}
