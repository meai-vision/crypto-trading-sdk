package com.meaivision.trading.base.spot;

import com.meaivision.trading.base.spot.exception.OutcomeUnknownException;
import com.meaivision.trading.base.spot.exception.SpotException;
import com.meaivision.trading.base.spot.model.ClientOrderId;
import com.meaivision.trading.base.spot.model.NewOrder;
import com.meaivision.trading.base.spot.model.Order;
import com.meaivision.trading.base.spot.model.SpotOrderStatus;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.function.Supplier;

/**
 * For exchanges that only acknowledge an order or a cancellation and carry it out afterwards: what
 * became of it is read back. Nothing is ever sent a second time.
 */
public final class ReadBack {

  private static final int LOOKUPS = 10;
  private static final Duration BETWEEN_LOOKUPS = Duration.ofMillis(200);

  private final Consumer<Duration> pause;

  public ReadBack(Consumer<Duration> pause) {
    this.pause = pause;
  }

  /** Looks until what is wanted shows, or the patience ends. */
  public <T> Optional<T> await(Supplier<Optional<T>> look, Predicate<T> wanted) {
    for (int lookup = 0; lookup < LOOKUPS; lookup++) {
      Optional<T> found = look.get().filter(wanted);
      if (found.isPresent()) {
        return found;
      }
      pause.accept(BETWEEN_LOOKUPS);
    }
    return Optional.empty();
  }

  /** The order as the exchange lists it, or, while it does not, as merely taken. */
  public Order placed(NewOrder order, String exchangeId, Supplier<Optional<Order>> look) {
    return await(look, listed -> true).orElseGet(() -> acknowledged(order, exchangeId));
  }

  /**
   * @throws OutcomeUnknownException if the order does not show as closed
   */
  public Order cancelled(ClientOrderId id, Supplier<Optional<Order>> look) {
    String message = "The cancellation was accepted, but cannot be read back: " + id;
    Optional<Order> closed;
    try {
      closed = await(look, order -> !order.status().isOpen());
    } catch (SpotException e) {
      throw new OutcomeUnknownException(message, e);
    }
    return closed.orElseThrow(() -> new OutcomeUnknownException(message));
  }

  /** An order the exchange took but does not list yet: all that is known of it. */
  public static Order acknowledged(NewOrder order, String exchangeId) {
    return new Order(
        order.instrument(),
        order.clientOrderId(),
        exchangeId,
        order.side(),
        order.type(),
        order.quantity(),
        order.price(),
        order.trigger(),
        BigDecimal.ZERO,
        SpotOrderStatus.NEW,
        Instant.now());
  }
}
