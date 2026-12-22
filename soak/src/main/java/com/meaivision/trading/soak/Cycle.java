package com.meaivision.trading.soak;

import com.meaivision.trading.base.spot.model.ClientOrderId;
import java.time.Instant;

/**
 * One purchase and its way out. Every order of a cycle carries the cycle's id in its own, so what
 * the cycle holds can always be worked out from the exchange's records alone, after a restart
 * included.
 *
 * @param since the exchange's time shortly before the first order, to read fills from
 */
public record Cycle(String id, EntryKind entry, Instant since) {

  private static final String PREFIX = "soak";

  public ClientOrderId buyId() {
    return orderId("buy");
  }

  public ClientOrderId takeId() {
    return orderId("take");
  }

  public ClientOrderId stopId() {
    return orderId("stop");
  }

  /** A sale can be tried again, and no two tries share an id. */
  public ClientOrderId saleId(Instant at) {
    return orderId("sell" + Long.toString(at.toEpochMilli(), 36));
  }

  public boolean owns(ClientOrderId orderId) {
    return orderId.value().startsWith(PREFIX + id);
  }

  private ClientOrderId orderId(String role) {
    return new ClientOrderId(PREFIX + id + role);
  }
}
