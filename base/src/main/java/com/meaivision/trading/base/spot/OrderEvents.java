package com.meaivision.trading.base.spot;

/** The stream of what happens to the account's orders. */
public interface OrderEvents {

  /**
   * Events come to the listener one at a time, in order, until the subscription is closed. Nothing
   * is certain to be reported before the listener heard {@code Resynced}: wait for it before
   * placing orders whose events matter.
   */
  Subscription subscribe(OrderEventListener listener);

  interface Subscription extends AutoCloseable {
    @Override
    void close();
  }
}
