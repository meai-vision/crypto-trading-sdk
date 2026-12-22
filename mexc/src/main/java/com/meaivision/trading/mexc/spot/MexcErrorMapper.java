package com.meaivision.trading.mexc.spot;

import com.fasterxml.jackson.databind.JsonNode;
import com.meaivision.trading.base.spot.exception.AuthenticationException;
import com.meaivision.trading.base.spot.exception.ExchangeUnavailableException;
import com.meaivision.trading.base.spot.exception.InsufficientBalanceException;
import com.meaivision.trading.base.spot.exception.OrderRejectedException;
import com.meaivision.trading.base.spot.exception.SpotException;
import com.meaivision.trading.base.spot.exception.UnknownOrderException;
import com.meaivision.trading.base.transport.http.ApiRequest;
import com.meaivision.trading.base.transport.http.ApiResponse;
import com.meaivision.trading.base.transport.http.ErrorMapper;
import com.meaivision.trading.base.util.JsonUtils;
import java.util.Set;

/** Turns MEXC's {@code code} and {@code msg} into the SDK's errors. */
final class MexcErrorMapper implements ErrorMapper {

  private static final Set<Integer> NOT_AUTHENTICATED =
      Set.of(400, 401, 602, 10072, 700001, 700002, 700006, 700007);
  private static final Set<Integer> NOT_ENOUGH = Set.of(10101, 30004, 30005);
  private static final Set<Integer> NO_SUCH_ORDER = Set.of(-2011, -2013, 22222);
  private static final int CLOCK_OFF = 700003;

  private final Runnable onClockOff;

  MexcErrorMapper(Runnable onClockOff) {
    this.onClockOff = onClockOff;
  }

  @Override
  public SpotException map(ApiRequest request, ApiResponse response) {
    String call = request.method() + " " + request.path() + " answered " + response.status();
    try {
      JsonNode answer = JsonUtils.convertToJsonTree(response.body());
      if (answer.has("code")) {
        return map(answer.path("code").asInt(), answer.path("msg").asText());
      }
    } catch (RuntimeException e) {
      // not MEXC's own answer: something in front of it spoke
    }
    return new ExchangeUnavailableException(call);
  }

  SpotException map(int code, String message) {
    String said = code + " " + message;
    if (code == CLOCK_OFF) {
      // refused before it was looked at
      onClockOff.run();
      return new ExchangeUnavailableException(said);
    }
    if (NOT_AUTHENTICATED.contains(code)) {
      return new AuthenticationException(said);
    }
    if (NOT_ENOUGH.contains(code)) {
      return new InsufficientBalanceException(said);
    }
    if (NO_SUCH_ORDER.contains(code)) {
      return new UnknownOrderException(said);
    }
    return new OrderRejectedException(said);
  }
}
