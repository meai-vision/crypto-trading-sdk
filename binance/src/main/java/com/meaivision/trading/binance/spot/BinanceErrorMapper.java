package com.meaivision.trading.binance.spot;

import com.fasterxml.jackson.databind.JsonNode;
import com.meaivision.trading.base.spot.exception.AuthenticationException;
import com.meaivision.trading.base.spot.exception.DuplicateOrderException;
import com.meaivision.trading.base.spot.exception.ExchangeUnavailableException;
import com.meaivision.trading.base.spot.exception.InsufficientBalanceException;
import com.meaivision.trading.base.spot.exception.OrderRejectedException;
import com.meaivision.trading.base.spot.exception.OutcomeUnknownException;
import com.meaivision.trading.base.spot.exception.RateLimitedException;
import com.meaivision.trading.base.spot.exception.SpotException;
import com.meaivision.trading.base.spot.exception.UnknownOrderException;
import com.meaivision.trading.base.transport.http.ApiRequest;
import com.meaivision.trading.base.transport.http.ApiResponse;
import com.meaivision.trading.base.transport.http.ErrorMapper;
import com.meaivision.trading.base.util.JsonUtils;
import java.time.Duration;

/** Binance's error codes as the SDK's exceptions. */
final class BinanceErrorMapper implements ErrorMapper {

  private static final int FIREWALL_BLOCKED = 403;

  private final Runnable onStaleTimestamp;

  /**
   * @param onStaleTimestamp called when Binance refused a time stamp, to set the clock again
   */
  BinanceErrorMapper(Runnable onStaleTimestamp) {
    this.onStaleTimestamp = onStaleTimestamp;
  }

  @Override
  public SpotException map(ApiRequest request, ApiResponse response) {
    String call = request.method() + " " + request.path() + " answered " + response.status();
    if (response.status() == FIREWALL_BLOCKED) {
      return new ExchangeUnavailableException(call + ": blocked by Binance's firewall");
    }
    JsonNode error = bodyOf(response);
    return map(
        request.isWrite(), error.path("code").asInt(), call + ": " + error.path("msg").asText());
  }

  SpotException map(boolean write, int code, String message) {
    String text = code + " " + message;
    return switch (code) {
      // no Binance answer at all, so the request never reached the matching engine
      case 0 -> new ExchangeUnavailableException(message);
      case -1000, -1001, -1006, -1007, -1008 ->
          write ? new OutcomeUnknownException(text) : new ExchangeUnavailableException(text);
      case -1003 -> new RateLimitedException(text, Duration.ofMinutes(1));
      case -1015 -> new RateLimitedException(text, Duration.ofSeconds(10));
      case -1021 -> staleTimestamp(text);
      case -1022, -2014, -2015 -> new AuthenticationException(text);
      case -2010 -> rejection(text);
      case -2011 ->
          text.contains("Unknown order")
              ? new UnknownOrderException(text)
              : new OrderRejectedException(text);
      case -2013 -> new UnknownOrderException(text);
      default -> new OrderRejectedException(text);
    };
  }

  private SpotException staleTimestamp(String text) {
    onStaleTimestamp.run();
    return new ExchangeUnavailableException("The clock was off, nothing was done: " + text);
  }

  /** Binance puts every refusal of the matching engine under one code; the text tells which. */
  private static SpotException rejection(String text) {
    if (text.contains("insufficient balance")) {
      return new InsufficientBalanceException(text);
    }
    if (text.contains("Duplicate order")) {
      return new DuplicateOrderException(text);
    }
    return new OrderRejectedException(text);
  }

  private static JsonNode bodyOf(ApiResponse response) {
    try {
      return JsonUtils.convertToJsonTree(response.body());
    } catch (RuntimeException e) {
      return JsonUtils.convertToJsonTree("{}");
    }
  }
}
