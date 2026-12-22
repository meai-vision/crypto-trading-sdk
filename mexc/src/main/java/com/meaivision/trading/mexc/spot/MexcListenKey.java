package com.meaivision.trading.mexc.spot;

import static com.meaivision.trading.base.util.JsonFields.text;

import com.meaivision.trading.base.spot.exception.SpotException;
import com.meaivision.trading.base.transport.http.ApiRequest.Method;
import com.meaivision.trading.base.transport.stream.Scheduler;
import java.time.Duration;
import java.util.Map;

/**
 * The key a private stream is opened with. It is kept and renewed rather than asked for on every
 * connection: an account may hold only so many.
 */
final class MexcListenKey {

  private static final String PATH = "/api/v3/userDataStream";
  private static final Duration RENEWED_EVERY = Duration.ofMinutes(30);

  private final MexcApi api;
  private final Scheduler scheduler;
  private String key;

  MexcListenKey(MexcApi api, Scheduler scheduler) {
    this.api = api;
    this.scheduler = scheduler;
  }

  synchronized String current() {
    if (key == null) {
      key = api.signed(Method.POST, PATH, Map.of(), 1, answer -> text(answer, "listenKey"));
      renewLater(key);
    }
    return key;
  }

  private void renewLater(String renewed) {
    scheduler.schedule(() -> renew(renewed), RENEWED_EVERY);
  }

  private synchronized void renew(String renewed) {
    if (!renewed.equals(key)) {
      return;
    }
    try {
      api.signed(Method.PUT, PATH, Map.of("listenKey", renewed), 1, answer -> answer);
      renewLater(renewed);
    } catch (SpotException e) {
      // the next connection asks for a new one
      key = null;
    }
  }
}
