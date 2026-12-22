package com.meaivision.trading.bybit.spot;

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
import java.time.Duration;
import java.util.Set;

/**
 * Turns Bybit's {@code retCode} into the SDK's errors. Bybit mostly reports a refusal inside an
 * answer with status 200, so {@link BybitApi} asks for every answer.
 */
final class BybitErrorMapper implements ErrorMapper {

  /** Bybit does not say whether such a request was carried out. */
  private static final Set<Integer> OUTCOME_UNKNOWN =
      Set.of(10000, 10016, 170001, 170007, 170035, 170146, 170147, 170212, 170234);

  private static final Set<Integer> NOT_AUTHENTICATED =
      Set.of(-2015, 10003, 10004, 10005, 10007, 10010, 33004);
  private static final Set<Integer> TOO_MANY = Set.of(10006, 10018, 170005, 170222);
  private static final Set<Integer> NOT_ENOUGH = Set.of(110004, 110007, 110012, 170131);
  private static final Set<Integer> DUPLICATE = Set.of(110072, 170141);
  private static final Set<Integer> NO_SUCH_ORDER = Set.of(110001, 170213);
  private static final int CLOCK_OFF = 10002;

  /** The IP limit answers 403 and asks to stay away at least this long. */
  private static final Duration BANNED_FOR = Duration.ofMinutes(10);

  private static final Duration BUSY_FOR = Duration.ofSeconds(1);
  private static final int FORBIDDEN = 403;

  private final Runnable onClockOff;

  BybitErrorMapper(Runnable onClockOff) {
    this.onClockOff = onClockOff;
  }

  @Override
  public SpotException map(ApiRequest request, ApiResponse response) {
    String call = request.method() + " " + request.path() + " answered " + response.status();
    if (response.status() == FORBIDDEN) {
      return new RateLimitedException(call, BANNED_FOR);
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
    if (DUPLICATE.contains(code)) {
      return new DuplicateOrderException(said);
    }
    if (NO_SUCH_ORDER.contains(code)) {
      return new UnknownOrderException(said);
    }
    return new OrderRejectedException(said);
  }
}
