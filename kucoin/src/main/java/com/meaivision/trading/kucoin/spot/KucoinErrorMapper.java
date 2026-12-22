package com.meaivision.trading.kucoin.spot;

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

/** Turns KuCoin's {@code code} and {@code msg} into the SDK's errors. */
final class KucoinErrorMapper implements ErrorMapper {

  /** KuCoin does not say whether such a request was carried out. */
  private static final Set<Integer> OUTCOME_UNKNOWN = Set.of(230005, 500000);

  private static final Set<Integer> NOT_AUTHENTICATED =
      Set.of(401, 400001, 400003, 400004, 400005, 400006, 400007, 400008);
  private static final Set<Integer> NOT_ENOUGH = Set.of(200004, 102421);
  private static final int PARAMETER_ERROR = 400100;
  private static final int DUPLICATE = 102426;
  private static final int CLOCK_OFF = 400002;
  private static final int TOO_MANY = 429000;

  private static final Duration BUSY_FOR = Duration.ofSeconds(2);

  private final Runnable onClockOff;

  KucoinErrorMapper(Runnable onClockOff) {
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
      // not KuCoin's own answer: something in front of it spoke
    }
    return new ExchangeUnavailableException(call);
  }

  SpotException map(boolean write, int code, String message) {
    String said = code + " " + message;
    String words = message.toLowerCase(Locale.ROOT);
    if (OUTCOME_UNKNOWN.contains(code)) {
      return write ? new OutcomeUnknownException(said) : new ExchangeUnavailableException(said);
    }
    if (code == CLOCK_OFF) {
      // refused before it was looked at
      onClockOff.run();
      return new ExchangeUnavailableException(said);
    }
    if (code == TOO_MANY) {
      return new RateLimitedException(said, BUSY_FOR);
    }
    if (NOT_AUTHENTICATED.contains(code)) {
      return new AuthenticationException(said);
    }
    if (NOT_ENOUGH.contains(code) || code == PARAMETER_ERROR && words.contains("insufficient")) {
      return new InsufficientBalanceException(said);
    }
    if (code == DUPLICATE) {
      return new DuplicateOrderException(said);
    }
    // KuCoin lists no code for a missing order, only its wording
    // a missing trading pair is worded alike, hence the order has to be named
    boolean missing =
        words.contains("not exist") || words.contains("not_exist") || words.contains("notexist");
    if (missing && words.contains("order")) {
      return new UnknownOrderException(said);
    }
    return new OrderRejectedException(said);
  }
}
