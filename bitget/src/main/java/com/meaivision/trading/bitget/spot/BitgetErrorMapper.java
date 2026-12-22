package com.meaivision.trading.bitget.spot;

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
import java.util.Locale;
import java.util.Set;

/** Turns Bitget's {@code code} and {@code msg} into the SDK's errors. */
final class BitgetErrorMapper implements ErrorMapper {

  /** Time-outs and system faults: Bitget does not say whether such a request was carried out. */
  private static final Set<Integer> OUTCOME_UNKNOWN = Set.of(40010, 40015, 40725, 45001);

  private static final Set<Integer> NOT_AUTHENTICATED =
      Set.of(40001, 40002, 40003, 40006, 40009, 40011, 40012, 40014, 40016, 40018, 40037, 40301);
  private static final Set<Integer> CLOCK_OFF = Set.of(30005, 40004, 40005, 40008);
  private static final Set<Integer> TOO_MANY = Set.of(1001, 30006, 30007, 50009);
  private static final Set<Integer> NOT_ENOUGH = Set.of(40711, 40712, 40762, 43012);
  private static final Set<Integer> NO_SUCH_ORDER = Set.of(33014, 40109, 40768, 43001);

  private static final Duration BUSY_FOR = Duration.ofSeconds(2);

  private final Runnable onClockOff;

  BitgetErrorMapper(Runnable onClockOff) {
    this.onClockOff = onClockOff;
  }

  @Override
  public SpotException map(ApiRequest request, ApiResponse response) {
    String call = request.method() + " " + request.path() + " answered " + response.status();
    try {
      JsonNode answer = JsonUtils.convertToJsonTree(response.body());
      if (answer.has("code")) {
        return map(request.isWrite(), answer.path("code").asInt(), answer.path("msg").asText());
      }
    } catch (RuntimeException e) {
      // not Bitget's own answer: something in front of it spoke
    }
    return new ExchangeUnavailableException(call);
  }

  SpotException map(boolean write, int code, String message) {
    String said = code + " " + message;
    if (OUTCOME_UNKNOWN.contains(code)) {
      return write ? new OutcomeUnknownException(said) : new ExchangeUnavailableException(said);
    }
    if (CLOCK_OFF.contains(code)) {
      // refused before it was looked at
      onClockOff.run();
      return new ExchangeUnavailableException(said);
    }
    if (TOO_MANY.contains(code)) {
      return new RateLimitedException(said, BUSY_FOR);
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
    // no code is listed for a client id used before, only its wording
    if (message.toLowerCase(Locale.ROOT).contains("duplicate")) {
      return new DuplicateOrderException(said);
    }
    return new OrderRejectedException(said);
  }
}
