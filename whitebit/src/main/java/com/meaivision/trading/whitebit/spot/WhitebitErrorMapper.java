package com.meaivision.trading.whitebit.spot;

import com.fasterxml.jackson.databind.JsonNode;
import com.meaivision.trading.base.spot.exception.AuthenticationException;
import com.meaivision.trading.base.spot.exception.DuplicateOrderException;
import com.meaivision.trading.base.spot.exception.ExchangeUnavailableException;
import com.meaivision.trading.base.spot.exception.InsufficientBalanceException;
import com.meaivision.trading.base.spot.exception.OrderRejectedException;
import com.meaivision.trading.base.spot.exception.SpotException;
import com.meaivision.trading.base.spot.exception.UnknownOrderException;
import com.meaivision.trading.base.transport.http.ApiRequest;
import com.meaivision.trading.base.transport.http.ApiResponse;
import com.meaivision.trading.base.transport.http.ErrorMapper;
import com.meaivision.trading.base.util.JsonUtils;
import java.util.Locale;

/** Turns WhiteBIT's codes and, where they disagree with each other, its words into errors. */
final class WhitebitErrorMapper implements ErrorMapper {

  private static final int NOT_ENOUGH_BALANCE = 10;
  private static final int DUPLICATE_ID = 36;

  private final Runnable onClockOff;

  WhitebitErrorMapper(Runnable onClockOff) {
    this.onClockOff = onClockOff;
  }

  @Override
  public SpotException map(ApiRequest request, ApiResponse response) {
    String call = request.method() + " " + request.path() + " answered " + response.status();
    JsonNode answer;
    try {
      answer = JsonUtils.convertToJsonTree(response.body());
    } catch (RuntimeException e) {
      // not WhiteBIT's own answer: something in front of it spoke
      return new ExchangeUnavailableException(call);
    }
    String said = call + " " + answer;
    String words = said.toLowerCase(Locale.ROOT);
    int code = answer.path("code").asInt(-1);
    if (response.status() == 401 || response.status() == 403 || words.contains("unauthorized")) {
      return new AuthenticationException(said);
    }
    if (words.contains("nonce")) {
      onClockOff.run();
      return new ExchangeUnavailableException(said);
    }
    if (code == DUPLICATE_ID) {
      return new DuplicateOrderException(said);
    }
    if (code == NOT_ENOUGH_BALANCE || words.contains("not enough balance")) {
      return new InsufficientBalanceException(said);
    }
    if (words.contains("order") && words.contains("not found")) {
      return new UnknownOrderException(said);
    }
    return new OrderRejectedException(said);
  }
}
