package com.meaivision.trading.base.transport.http;

import com.meaivision.trading.base.spot.exception.SpotException;

/**
 * Turns an exchange's refusal (a 4xx answer) into the matching exception. Where an exchange has an
 * error code that means "it may or may not have been done", a write with that code must become an
 * {@code OutcomeUnknownException}, never a refusal.
 */
public interface ErrorMapper {

  SpotException map(ApiRequest request, ApiResponse response);
}
