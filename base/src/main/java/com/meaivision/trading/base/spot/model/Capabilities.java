package com.meaivision.trading.base.spot.model;

/**
 * What an exchange can do with an account's orders. The SDK does not imitate what is missing: a
 * program that needs a stop on the exchange must know that there is none.
 *
 * <p>Some exchanges trigger only as a stop (a sale when the price falls, a purchase when it rises)
 * and refuse the other two with {@code NotSupportedException}, as they refuse a kind of order they
 * cannot size.
 *
 * @param conditionalMarket a market order can wait for a trigger on the exchange
 * @param conditionalLimit a limit order can wait for a trigger on the exchange
 * @param oneCancelsOther a take profit and a stop can cover the same coins
 * @param conditionalLocksFunds a waiting conditional order already holds its money or coins
 */
public record Capabilities(
    boolean conditionalMarket,
    boolean conditionalLimit,
    boolean oneCancelsOther,
    boolean conditionalLocksFunds) {

  public static final Capabilities ALL = new Capabilities(true, true, true, true);

  public boolean supportsTrigger(SpotOrderType type) {
    return type == SpotOrderType.MARKET ? conditionalMarket : conditionalLimit;
  }
}
