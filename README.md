# Crypto Trading SDK

<div align="center">



[![License](https://img.shields.io/badge/license-Apache%20License%202.0-blue?style=flat-square)](LICENSE)
[![PRs Welcome](https://img.shields.io/badge/PRs-welcome-brightgreen.svg?style=flat-square)](http://makeapullrequest.com)

**A powerful, unified, and type-safe SDK for crypto trading.**

[Documentation] • [Examples] • [Contributing] • [Discord/Community]

</div>

---

> **⚠️ IMPORTANT: Work in Progress / Pre-Alpha**
>
> This SDK is currently under active development and **has not yet been released** to Maven Central.
> APIs are subject to change without notice. Use for testing or development purposes only.

---

## 🚀 Overview

**Crypto Trading SDK** is a Java library for connecting to cryptocurrency exchanges through one interface. Spot
trading is unified for eight exchanges; only Binance has been run against an account, and only on its test network.
The plan and the state of each exchange: [docs/SPOT-TRADING-PLAN.md](docs/SPOT-TRADING-PLAN.md).

Whether you are building an AI-driven trading bot, a portfolio tracker, or an arbitrage tool, this SDK provides the
building blocks you need.

## ✨ What works today

Unified spot trading: instruments, balances, past trades, limit orders, open orders, order events.

| Exchange | Market buy in coins | Stop on the exchange | Take and stop as a pair | Test environment | Run with an account |
|---|---|---|---|---|---|
| Binance | yes | yes | yes | testnet | yes, testnet |
| Bybit | yes | yes | no | testnet | no |
| OKX | yes | yes | no | demo | no |
| WhiteBIT | yes | yes, as a stop only | no | **none** | no |
| KuCoin | yes | no | no | **none** | no |
| MEXC | yes | no | no | **none** | no |
| Gate | **no** | no | no | testnet | no |
| Bitget | **no** | no | no | **none here** | no |

Outside the unified contract: Binance futures, wallet and market data; wallet balances of Bybit, OKX and WhiteBIT.
The older Binance order event stream no longer works (Binance retired its listen key).

## Unified spot trading (new)

`base` holds one contract for spot trading (`com.meaivision.trading.base.spot`) and the `simulator` module is its
first implementation: an exchange in memory, for testing a program without network or money. Adapters for real
exchanges implement the same interfaces, so the program does not change.

```java
SimulatedExchange exchange = new SimulatedExchange();
Instrument btc = new Instrument("BTC", "USDT");
exchange.list(new InstrumentRules(btc, new BigDecimal("0.01"), new BigDecimal("0.00001"),
    new BigDecimal("0.00001"), new BigDecimal("5"), TradingStatus.TRADING));
exchange.deposit("USDT", new BigDecimal("100"));
exchange.trade(btc, new BigDecimal("50000"), BigDecimal.ONE);

// buy when the price falls to 47500
exchange.orders().place(
    NewOrder.market(btc, Side.BUY, new BigDecimal("0.0004"), ClientOrderId.random())
        .when(new Trigger(new BigDecimal("47500"), Trigger.Direction.FALLS_TO)));
```

What a program on this contract must do:

- Give every order its own `ClientOrderId`. After an `OutcomeUnknownException` look the order up by it; never send
  again without looking.
- Treat fills as possibly repeated (same `tradeId`) and, after a `Resynced` event, read orders and fills back.
- Sell what the balance holds: a fee taken in the bought coin leaves less than was bought.
- Size a buy above `InstrumentRules.minSellableQuantity` at the price it would be given up at.
- Ask `capabilities()` before relying on a stop: not every exchange can hold one.

To reconcile after a restart, ask for the whole account: `account().balances()` lists every asset held and
`orders().open()` every waiting order on all pairs. They cost far more of an exchange's allowance than the calls for
one asset or pair, so do not poll them. See
[what each exchange gives](docs/SPOT-TRADING-PLAN.md#listings-of-the-whole-account-trex-12).

The `base` test jar carries `SpotExchangeContract`, the tests every implementation must pass.

### Binance spot (round trip passed on the test network, not used by a program yet)

`binance` module, package `com.meaivision.trading.binance.spot`. It does not use the older Binance classes.

```java
// Environment.TEST is Binance's test network, with play money
try (SpotExchange exchange =
    BinanceSpotExchange.open(Environment.TEST, new ApiCredentials(apiKey, secretKey, null))) {
  exchange.events().subscribe(listener); // wait for Resynced before placing orders
  exchange.orders().place(order);
}
```

`BinanceSpotExchange.openPublic(...)` gives trading rules and server time without keys.

To check the adapter against the test network, create an HMAC key at <https://testnet.binance.vision> and keep it
in a file outside the repository, readable only by you (never a key of a real account):

```bash
# ~/.config/tradex/binance-testnet.env
BINANCE_TESTNET_API_KEY=
BINANCE_TESTNET_SECRET_KEY=
```

Checks that place nothing: signed reads and the event stream, validation of the parameters of each kind of order
(`/api/v3/order/test`), and the stream coming back after a cut and after silence (over a minute):

```bash
set -a && . ~/.config/tradex/binance-testnet.env && set +a && mvn verify -Dtest='BinanceTestnet*CheckTest,BinanceTestnetAccountTest,BinanceTestnetStreamTest' -Dsurefire.failIfNoSpecifiedTests=false
```

Round trip (places orders, so it also needs `BINANCE_TESTNET_ORDERS=true`): it buys and sells a little BTC with play
money and leaves no open order when it passes.

```bash
set -a && . ~/.config/tradex/binance-testnet.env && set +a && BINANCE_TESTNET_ORDERS=true mvn verify -Dtest=BinanceTestnetTest -Dsurefire.failIfNoSpecifiedTests=false
```

### Soak run (the `soak` module, not published)

A program that uses only the unified contract and runs buy, take-and-stop, sell cycles on Binance's test network for
days, checking each cycle against the exchange's records. Keys as above (`~/.config/tradex/binance-testnet.env`).

```bash
soak/run.sh check   # reads the account and the event stream, places nothing
soak/run.sh trade   # places orders with play money; Ctrl+C sells what is held and ends
```

The journal is `~/.local/share/tradex/soak/journal.jsonl`; a `soak.yml` next to it replaces the defaults of
[`soak.yml`](soak/src/main/resources/soak.yml). A restart first sells what an interrupted cycle left.
A cycle's result is the money it got back less what it paid, plus the coins it kept (`left`) at the last price.

### Bybit spot (not yet run with an account)

`bybit` module, package `com.meaivision.trading.bybit.spot`, for a Unified Trading Account: `BybitSpotExchange.open(environment, credentials)`.
It offers conditional orders but **no pair of a take and a stop** for coins already held: `protection()` is empty.

To check it against <https://testnet.bybit.com>, keep a test key in `~/.config/tradex/bybit-testnet.env`
(`BYBIT_TESTNET_API_KEY=` and `BYBIT_TESTNET_SECRET_KEY=`, readable only by you). Read-only:

```bash
set -a && . ~/.config/tradex/bybit-testnet.env && set +a && mvn verify -Dtest=BybitTestnetTest -Dsurefire.failIfNoSpecifiedTests=false
```

With `BYBIT_TESTNET_ORDERS=true` it also places orders with play money (a round trip).

### OKX spot (not yet run with an account)

`okx` module, package `com.meaivision.trading.okx.spot`, for a trading account in Spot mode: `OkxSpotExchange.open(environment, credentials)`; OKX keys come with a passphrase. Global domains only.
It offers trigger orders; `protection()` is empty.

To check it in demo trading (create a demo API key there), keep it in `~/.config/tradex/okx-demo.env`
(`OKX_DEMO_API_KEY=`, `OKX_DEMO_SECRET_KEY=`, `OKX_DEMO_PASSPHRASE=`, readable only by you). Read-only:

```bash
set -a && . ~/.config/tradex/okx-demo.env && set +a && mvn verify -Dtest=OkxDemoTest -Dsurefire.failIfNoSpecifiedTests=false
```

With `OKX_DEMO_ORDERS=true` it also places orders with play money.

### KuCoin spot (not yet run with an account)

`kucoin` module, package `com.meaivision.trading.kucoin.spot`: `KucoinSpotExchange.open(Environment.PRODUCTION, credentials)`; KuCoin keys come with a passphrase. Money to trade must be in the "trade" account.

**KuCoin has no test network**, so every call with keys touches real money. Plain orders only: conditional orders and `protection()` are not offered.

### MEXC spot (not yet run with an account)

`mexc` module, package `com.meaivision.trading.mexc.spot`: `MexcSpotExchange.open(Environment.PRODUCTION, credentials)`.

**MEXC has no test network**, so every call with keys touches real money. Its API places no conditional orders: there is no stop on the exchange.

### Bitget spot (not yet run with an account)

`bitget` module, package `com.meaivision.trading.bitget.spot`, classic account: `BitgetSpotExchange.open(Environment.PRODUCTION, credentials)`.

Only real money (`TEST` is refused). Market buys are not offered (Bitget sizes them in money); no conditional orders.

### Gate spot (not yet run with an account)

`gate` module, package `com.meaivision.trading.gate.spot`: `GateSpotExchange.open(environment, credentials)`. Market buys are not offered (Gate sizes them in money); no conditional orders.

To check it against Gate's testnet, keep a test key in `~/.config/tradex/gate-testnet.env`
(`GATE_TESTNET_API_KEY=`, `GATE_TESTNET_SECRET_KEY=`, readable only by you). Read-only:

```bash
set -a && . ~/.config/tradex/gate-testnet.env && set +a && mvn verify -Dtest=GateTestnetTest -Dsurefire.failIfNoSpecifiedTests=false
```

With `GATE_TESTNET_PRICE=<about the testnet price>` it also places orders with play money.

### WhiteBIT spot (not yet run with an account)

`whitebit` module, package `com.meaivision.trading.whitebit.spot`: `WhitebitSpotExchange.open(Environment.PRODUCTION, credentials)`.

Only real money (WhiteBIT has no test network). Conditional orders work as stops only: a sale when the price falls, a limit purchase when it rises.

## 📋 Prerequisites

Before you begin, ensure you have met the following requirements:

* **Java 21** or higher: This SDK utilizes modern Java features (Records, Pattern Matching, Virtual Threads).
* **Stable Internet Connection**: Critical for maintaining WebSocket connections and executing low-latency trades.
* **No Framework Required**: This is a standalone Java library. It does **not** require Spring Boot or any heavy
  containers to run.

## 📦 Installation

You can include the SDK in any standard Java application using Maven or Gradle.

### Maven

1. Run `mvn clean install` before going to the next steps.
2. Add the following dependency to your `pom.xml`:
    ```xml
    <dependency>
        <groupId>com.meaivision.crypto-trading-sdk</groupId>
        <artifactId>api</artifactId>
        <version>0.2.0-SNAPSHOT</version>
    </dependency>
    ```
3. Reload/resync maven in your project.

## 🤝 Contributing

We welcome contributions from both platform developers and external contributors.
Please read our **[Contributing Guidelines](./CONTRIBUTING.md)** before creating branches, commits, or pull requests.
The guidelines describe coding style, branch naming rules, commit conventions, Javadoc requirements, and the workflow
for submitting changes.

## 📄 License

Copyright 2025 MEAI VISION

Licensed under the Apache License, Version 2.0 (the "License");
you may not use this file except in compliance with the License.
You may obtain a copy of the License at

    http://www.apache.org/licenses/LICENSE-2.0

Unless required by applicable law or agreed to in writing, software
distributed under the License is distributed on an "AS IS" BASIS,
WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
See the License for the specific language governing permissions and
limitations under the License.