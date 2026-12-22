package com.meaivision.trading.okx.spot;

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
import java.util.Set;

/** Turns OKX's {@code code} and {@code sCode} into the SDK's errors. */
final class OkxErrorMapper implements ErrorMapper {

  /** OKX does not say whether such a request was carried out. */
  private static final Set<Integer> OUTCOME_UNKNOWN = Set.of(50001, 50004, 50013, 50026);

  private static final Set<Integer> NOT_AUTHENTICATED =
      Set.of(
          50008, 50101, 50103, 50104, 50105, 50106, 50107, 50110, 50111, 50112, 50113, 50114, 50120,
          60005, 60009, 60024);
  private static final Set<Integer> TOO_MANY = Set.of(50011, 50040, 50061);
  private static final Set<Integer> NOT_ENOUGH = Set.of(51008, 51119, 51127, 51131);
  private static final Set<Integer> NO_SUCH_ORDER =
      Set.of(51400, 51401, 51402, 51503, 51509, 51603);
  private static final int DUPLICATE = 51016;
  private static final int CLOCK_OFF = 50102;

  private static final Duration BUSY_FOR = Duration.ofSeconds(2);

  private final Runnable onClockOff;

  OkxErrorMapper(Runnable onClockOff) {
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
      // not OKX's own answer: something in front of it spoke
    }
    return new ExchangeUnavailableException(call);
  }

  SpotException map(boolean write, int code, String message) {
    String said = code + " " + message;
    if (OUTCOME_UNKNOWN.contains(code)) {
      return write ? new OutcomeUnknownException(said) : new ExchangeUnavailableException(said);
    }
    if (code == CLOCK_OFF) {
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
    if (code == DUPLICATE) {
      return new DuplicateOrderException(said);
    }
    if (NO_SUCH_ORDER.contains(code)) {
      return new UnknownOrderException(said);
    }
    return new OrderRejectedException(said);
  }
}
