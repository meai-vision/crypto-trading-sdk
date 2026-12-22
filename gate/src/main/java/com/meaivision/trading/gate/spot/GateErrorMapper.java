package com.meaivision.trading.gate.spot;

import com.fasterxml.jackson.databind.JsonNode;
import com.meaivision.trading.base.spot.exception.AuthenticationException;
import com.meaivision.trading.base.spot.exception.DuplicateOrderException;
import com.meaivision.trading.base.spot.exception.ExchangeUnavailableException;
import com.meaivision.trading.base.spot.exception.InsufficientBalanceException;
import com.meaivision.trading.base.spot.exception.OrderRejectedException;
import com.meaivision.trading.base.spot.exception.RateLimitedException;
import com.meaivision.trading.base.spot.exception.SpotException;
import com.meaivision.trading.base.spot.exception.UnknownOrderException;
import com.meaivision.trading.base.transport.http.ApiRequest;
import com.meaivision.trading.base.transport.http.ApiResponse;
import com.meaivision.trading.base.transport.http.ErrorMapper;
import com.meaivision.trading.base.util.JsonUtils;
import java.time.Duration;

/** Turns Gate's {@code label} into the SDK's errors. */
final class GateErrorMapper implements ErrorMapper {

  private static final Duration BUSY_FOR = Duration.ofSeconds(2);

  private final Runnable onClockOff;

  GateErrorMapper(Runnable onClockOff) {
    this.onClockOff = onClockOff;
  }

  @Override
  public SpotException map(ApiRequest request, ApiResponse response) {
    String call = request.method() + " " + request.path() + " answered " + response.status();
    try {
      JsonNode answer = JsonUtils.convertToJsonTree(response.body());
      if (answer.has("label")) {
        return map(answer.path("label").asText(), answer.path("message").asText());
      }
    } catch (RuntimeException e) {
      // not Gate's own answer: something in front of it spoke
    }
    return new ExchangeUnavailableException(call);
  }

  private SpotException map(String label, String message) {
    String said = label + " " + message;
    return switch (label) {
      case "INVALID_KEY", "INVALID_SIGNATURE", "IP_FORBIDDEN", "FORBIDDEN" ->
          new AuthenticationException(said);
      case "BALANCE_NOT_ENOUGH" -> new InsufficientBalanceException(said);
      case "ORDER_NOT_FOUND", "ORDER_CLOSED", "ORDER_CANCELLED" -> new UnknownOrderException(said);
      case "ORDER_EXISTS", "DUPLICATE_REQUEST", "REPEATED_CREATION" ->
          new DuplicateOrderException(said);
      case "TOO_MANY_REQUESTS" -> new RateLimitedException(said, BUSY_FOR);
      case "REQUEST_EXPIRED" -> {
        // refused before it was looked at
        onClockOff.run();
        yield new ExchangeUnavailableException(said);
      }
      default -> new OrderRejectedException(said);
    };
  }
}
