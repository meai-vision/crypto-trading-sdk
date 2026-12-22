# Unified spot trading: staged plan for all exchanges (TREX-1)

Status: stages 0, 1, 2 and 4-10 are built; stage 3 (the first real consumer) has had one run of about two hours. No adapter but Binance has been run with an account. The Binance adapter passed its round trip on the testnet on 2026-12-22 (see stage 2 for what that does not cover). The plan was written against `main` at `f26f692`. Exchange facts were looked up on 2026-12-22; "not verified" means exactly that.

## Goal

A program written once against `base` can trade spot on any supported exchange, against its test network, its production, or an in-memory simulator, by choosing an implementation. The SDK talks to exchanges. It holds no strategy, money management or risk policy: those belong to the program that uses it.

## Where the SDK started

| Area | State |
|---|---|
| Binance | spot create/cancel, futures, wallet, market and user streams |
| Bybit, OKX, WhiteBIT | wallet balances only |
| KuCoin, Gate, Bitget, MEXC | no module |
| Tests | few; until stage 0 the build picked a test runner too old for JUnit 5 and CI only compiled |

## Critical problems

Each can lose money, leave a position without an exit, or leak a key.

| # | Problem | Effect on a trading program | Fix | Stage |
|---|---|---|---|---|
| R1 | `BinanceUserDataStream` uses a spot listenKey; Binance [retired it on 2026-02-20](https://developers.binance.com/docs/binance-spot-api-docs) | no fill ever arrives: no exit is placed, the same coin can be bought again | user data subscription of the WebSocket API | 2 |
| R2 | `TradingClientSettings` is `@Data`: `toString()` prints the secret key and passphrase | one log line leaks the account | left out of `toString` and JSON (done); a new `ApiCredentials` comes with the contract | 0, 1 |
| R3 | user stream turns an unreadable number into `0.0` and only logs handler errors | a fill of zero, or a fill silently dropped | fail loudly: the error reaches the caller, no default numbers | 2 |
| R4 | streams have no reconnect, gap signal or staleness check | events lost without anyone knowing; decisions on a dead price | reconnect with backoff, `Disconnected`/`Resynced` events, watchdog; the caller re-reads orders after a resync | 1-2 |
| R5 | a timeout after sending an order says nothing about the order | a retry buys twice | a client order id is mandatory; `OutcomeUnknownException`; look the order up before any retry; no automatic retry of writes | 1 |
| R6 | no tick, step or minimum order for spot | orders rejected; a position that fell below the minimum cannot be sold | `InstrumentRules` with rounding helpers; the caller sizes buys so that the exit stays above the minimum | 1-2 |
| R7 | a fee can be taken in the bought coin | selling the bought quantity is rejected, the exit is missing | `Fill` carries fee and fee asset; sell what the balance holds, rounded down to the step | 1 |
| R8 | exchanges differ in what protects a position; some conditional orders lock the coins, some have no spot OCO | take and stop cannot both rest; a stop assumed to exist does not | `Capabilities` states it; no silent emulation | 1, per exchange |
| R9 | a stop-limit is skipped when the price jumps past its limit | the loss is not stopped in the crash it was meant for | offer stop-market where it exists, else a wide limit; report a triggered, unfilled stop | per exchange |
| R10 | no rate limiting | HTTP 429, then an IP ban that also cuts public market data for every program on that address | limiter per exchange and key, honour `Retry-After` | 1 |
| R11 | no server time offset | a drifting clock rejects every signed request, exits included | offset from server time, refreshed | 1 |
| R12 | nothing separates test from production; clients default to production | test code places real orders | `Environment` is a required argument of the new API, no default | 1 |
| R13 | `queryAllOrdersForSymbol` calls `myTrades` and maps trades as orders | state rebuilt after a restart is wrong | new queries; fix or deprecate the old method | 2 |
| R14 | Bybit, OKX, WhiteBIT services read the body without checking the HTTP status | an error page can read as an empty balance | the shared transport checks status and error codes | 1 |
| R15 | a symbol can be halted or delisted | orders rejected, position stuck | `InstrumentRules.status` | 1 |
| R17 | when a take fills in part, the exchange withdraws the whole stop | the rest of the position has no stop | the caller places a new stop for what is left after any partial fill; the simulator behaves the same | caller |
| R18 | an exchange accepts a client id again once its order is closed | a resend after a lost answer buys twice | never resend before `find` answered; the simulator accepts reused ids too | caller |
| R19 | a 429 for too many orders pauses every call of the adapter for `Retry-After` | cancels and exits wait as well | stay far below the order limit; a separate limiter for orders if a program gets near it | 3 |
| R20 | reading history can spend the minute's request weight | an exit waits up to a minute | Binance ids of past orders are read a thousand at a time (done) | 2 |
| R21 | a take and stop pair is refused when the last price is already outside it (a gap or a wide spread after the buy) | the position has no exit at all | the caller checks the prices against the last trade and, when refused, sells at once | caller |
| R22 | Bybit takes a spot trigger's direction from the current price | a stop already passed becomes an order for the opposite move | the adapter refuses a passed trigger and cancels one that was passed while it was placed | 4 |
| R23 | Bybit only acknowledges an order or a cancellation | a program acts on a state that is not there yet | the adapter reads the result back and never sends twice | 4 |
| R24 | Bybit drops cancelled orders from its lists after a while (and restarts clear the recent ones) | a lookup says "no such order" for one that was placed and cancelled | keep your own record of what was sent; do not resend on "not found" long after | caller |
| R25 | OKX accepts a client order id again once the earlier order is closed | a resend after a lost answer buys twice | never resend: look the id up first (as everywhere) | caller |
| R26 | OKX keeps a conditional order apart; the order it makes has its own identity | a stop's fill is not recognised as the stop's | the adapter maps it back to the caller's id in events, lookups and past trades; **confirm on demo** | 5 |
| R27 | OKX reports nothing on the stream adapted here while a conditional order waits or when it fails to fire | a program believes it has a stop that is gone | check stops with `find`; the `orders-algo` channel is still to be added | 5 |
| R28 | KuCoin has no test network | the first run with an account is with real money | `open(TEST)` throws; verify with the smallest orders, by the account's owner | 6 |
| R29 | KuCoin does not document which order a fired stop becomes | a program cannot tell whether its stop sold | conditional orders are not offered until seen on a real account | 6 |
| R30 | KuCoin keeps cancelled orders 2 days and filled ones 7 days | an old order looks as if it never existed | keep your own record; do not resend on "not found" long after | caller |
| R31 | MEXC does not say it refuses a client id used before | a repeated call buys twice | the adapter looks the id up before sending; two programs sending one id at once are not caught | 7 |
| R32 | MEXC places no conditional orders and has no test network | a stop exists only while the program runs; the first run is with real money | `Capabilities` says none; `open(TEST)` throws | caller |
| R33 | MEXC lists a month of trades and a week of orders | older history looks absent | keep your own record | caller |
| R34 | Bitget sizes a market buy in money, the SDK in coins | a different quantity is bought than was asked | market buys are refused (`NotSupportedException`); use a limit order that fills at once | 8 |
| R35 | Bitget's demo trading is not confirmed for spot | a "test" run could reach the real market | `open(TEST)` throws | 8 |
| R36 | Gate finds an order by the caller's id only while it is open | a filled order looks lost | the adapter remembers Gate's id and otherwise searches the latest closed orders (300); keep your own record | 9 |
| R37 | WhiteBIT triggers a sale only on a fall, a limit purchase only on a rise | a take profit cannot wait on the exchange | refused (`NotSupportedException`); watch the price and sell, or rest a limit sale | 10 |
| R38 | WhiteBIT writes its history late | a filled order looks lost | the adapter remembers the closed orders it has seen; keep your own record | 10 |
| R39 | WhiteBIT's stream formats are partly empty in its documentation | events are lost or misread | formats taken from the ccxt library; all 790 spot markets are subscribed at once, a limit is not documented - check with the first real key | 10 |
| R16 | rebuilding a `-SNAPSHOT` replaces the jar in `~/.m2` under programs running from it | a running program fails on the next class it loads | work under a new version, `0.2.0-SNAPSHOT`; programs run from their own copy of the jars | 0 |

## Design: one contract, one adapter per exchange

```
base      spot contract (below), errors, shared HTTP/WebSocket transport, contract tests
simulator in-memory exchange implementing the contract: local tests without network or money
binance, bybit, okx, whitebit, kucoin, gate, bitget, mexc: one adapter each
```

```java
public interface SpotExchange extends AutoCloseable {
  ExchangeId id();
  Capabilities capabilities();
  Instruments instruments();                // rules per instrument, server time
  SpotAccount account();                    // balances (one asset or all), fills
  SpotOrders orders();                      // place, cancel, get by client id, open orders (one pair or all)
  OrderEvents events();                     // order updates, fills, connection state
  Optional<ProtectiveOrders> protection();  // take and stop together (OCO), only where the exchange has it
}
```

Rules of the contract:

- A conditional order is an order with a `Trigger` (price and `FALLS_TO` or `RISES_TO`); each adapter maps it to its exchange's stop-loss or take-profit name.
- Client order ids are letters and digits, at most 28: the strictest limit among the exchanges (confirm per adapter).
- `Instrument(base, quote)`, never an exchange's string: the adapter writes `BTCUSDT`, `BTC-USDT` or `BTC_USDT`.
- Prices, quantities and fees are `BigDecimal`. Market data streams keep `double`.
- Enums for side, order type, time in force and status; an unknown value from an exchange is an error, not a guess.
- One exception tree under `TradingException`: insufficient balance, rejected by rules, duplicate id, unknown order, rate limited, authentication, outcome unknown.
- Events may repeat or arrive late: each fill has a trade id and the order's cumulative quantity.
- Credentials are passed in by the caller. The SDK reads no environment variables and logs no secrets, signatures or signed URLs.
- Thread safety and the callback thread are stated in Javadoc.

**Shared transport** (`java.net.http` and Jackson, no new dependency): timeouts, status checks, limiter, clock offset, redaction, WebSocket keep-alive and rotation. Each adapter adds only a `RequestSigner`, the endpoints and the mapping.

For Binance spot, this replaces `binance-connector-java` 3.4.1 in the new code. The alternative, upgrading the connector, keeps a second error and transport model for one exchange. Futures code is not touched.

**Compatibility.** The new contract stands beside the existing interfaces. `TradingServiceSpot`, `MarketDataStream`, `MarketDataProvider`, `AccountService`, `JsonUtils` and `TradingException` keep their signatures; old spot classes are deprecated once their replacement passes the contract tests.

## Listings of the whole account (TREX-12)

`SpotAccount.balances()` returns every asset of which something is held, free or locked; `balance(asset)` is read from
the same answer. `SpotOrders.open()` returns the waiting orders of all pairs, for a restart or an emergency.

| Exchange | Open orders of all pairs come from | How far it is confirmed |
|---|---|---|
| Binance | `openOrders` without a symbol (weight 80) | read on testnet with no order open; mapping covered by the fake |
| Bybit | `order/realtime` without `symbol` | documented; not run |
| OKX | `orders-pending` and `orders-algo-pending` without `instId` | not run |
| KuCoin | `orders/active/symbols`, then each pair | documented for the first call; not run |
| MEXC | `openOrders` without a symbol | **doubtful**: the documentation calls the symbol mandatory, the ccxt library leaves it out |
| Bitget | `unfilled-orders` without `symbol` | as the ccxt library does it; not run |
| Gate | `spot/open_orders` | documented; not run |
| WhiteBIT | `orders` without `market` | documented; not run |

Limits:

- The listing holds what `open(instrument)` holds. Stops made outside the SDK on the separate stop endpoints of Gate,
  KuCoin and Bitget are not in it, nor are OKX algo orders other than trigger orders.
- An order without an id of its own is listed under a made-up one (`<exchange>-<order id>`), by which most adapters
  cannot cancel it.
- There is no cancel-all: cancel the listed orders one by one.

## Exchanges

| Exchange | Test environment | Client order id | Order events | Protection of a position | Symbol |
|---|---|---|---|---|---|
| Binance | [testnet](https://developers.binance.com/docs/binance-spot-api-docs/testnet/general-info) | `newClientOrderId` | WebSocket API subscription | OCO | `BTCUSDT` |
| Bybit | testnet | `orderLinkId`, 36 chars | private [order stream](https://bybit-exchange.github.io/docs/v5/websocket/private/order) | conditional orders that lock nothing; **no pair of take and stop for coins already held** (TP/SL only attaches to a limit buy) | `BTCUSDT` |
| OKX | demo trading (public calls and stream checked) | `clOrdId`, unique only among open orders | private `orders` channel | trigger orders (`order-algo`); OCO exists but has **one** client id for both legs, so it is not offered yet | `BTC-USDT` |
| KuCoin | **none** | `clientOid` | private channel (token per connection) | plain orders only for now: what a fired stop becomes is undocumented | `BTC-USDT` |
| MEXC | **none** | `newClientOrderId`, a repeat is not documented as refused | private stream in protocol buffers, opened with a listen key | **none** in the API | `BTCUSDT` |
| Bitget | demo trading not confirmed for spot | `clientOid`, refusal of a repeat not documented | private `orders` and `fill` channels | plain orders only for now; **a market buy is sized in money** | `BTCUSDT` |
| Gate | testnet (public calls, refused keys and stream checked) | `text` = `t-` + id, refusal of a repeat not documented; finds only open orders | signed `spot.orders` and `spot.usertrades` | none offered: triggered orders cannot carry an id; **a market buy is sized in money** | `BTC_USDT` |
| WhiteBIT | none | `clientOrderId`, unique among open orders only | token, then `ordersPending` for every spot market and `deals` | stops only (the side decides the direction), no pair | `BTC_USDT` |

Signing differs (HMAC-SHA256 hex or base64, SHA512, passphrase); each adapter confirms its own at the start of its stage.

## Stages

Each stage is one or more `feat/TREX-<n>` branches, ends green in CI, and can be released without the later ones.

**Stage 0 - safety of what exists (done).** R2; version `0.2.0-SNAPSHOT`; test runner pinned and CI runs `mvn verify`; README no longer promises what is missing. No release to Maven Central before stage 3 (`release.yml` publishes on every GitHub release).

**Stage 1 - exchange-independent core (done).** Contract, exceptions, transport, rounding helpers, `simulator` (partial fills, rejects, duplicate and late events, disconnects), contract test suite published as a test jar.
Done. The simulator passes the suite with all capabilities and with none of the conditional ones. Still unproven: the transport has met no real exchange (tests use a local HTTP server and a minimal WebSocket server).

Each adapter must also: turn error codes meaning "execution unknown" into `OutcomeUnknownException`; reconnect its stream on a refused subscription (`ReconnectingStream.reconnect`); add binary frame support if its exchange needs it (MEXC does), which the connector refuses today.

**Stage 2 - Binance, the reference adapter.** In this order, each step useful and harmless on its own: public (instruments, time) -> signed reads (balances, open orders, fills) -> `testOrder` -> place, cancel, query -> event stream -> OCO.
Done when: the contract suite passes on recorded responses, and on testnet a buy is placed, filled, reported and protected, and survives a forced disconnect.

State (TREX-3): built. The contract suite passes against a fake written from Binance's documentation (not recorded responses, which need an account); signing matches the documented example; public calls and the WebSocket were run against the testnet. `testOrder` is used by the testnet check only, not by the adapter. `BinanceTestnetTest` places orders, opt-in by `BINANCE_TESTNET_ORDERS=true` (see the README). Checks that place nothing passed on the testnet on 2026-12-22:

- the signature, account, `myTrades`, open orders and the user data stream subscription are accepted;
- `/api/v3/order/test` accepts the parameters of market, limit and all four conditional types on both sides, and refuses an order below the minimum;
- the stream resubscribes after the socket is closed from our side, and after 60 s of silence.

First order run on the testnet (2026-12-22):

- a limit buy rested and was cancelled, a conditional buy waited and did lock funds, a market buy filled, events came with the expected fields;
- the fee of a buy was taken from the bought coin (0.00034 bought, 0.00033966 received);
- the pair was accepted, and cancelling one half cancelled both (status `CANCELED`);
- **defect found and fixed:** the answer to cancelling half of a pair has no order at its top, so the adapter reported an unknown outcome although the cancellation had worked. The documentation does not describe this answer; the adapter now reads the order back. The fake had answered with a single order. Check this on every exchange that follows.

Second run, after the fix: passed to its end. The market sell filled, `myTrades` with a start time alone returned both trades, no order was left open.

Not covered, and left to stage 3: a take or a stop actually triggering and filling, partial fills, a disconnect while an order is in flight, reading more than one page of history, the rate limits. The contract suite still runs against the fake, not against recorded responses.

`Capabilities` holds for the exchange as a whole; a symbol that does not allow stops or OCO rejects the order.

**Stage 3 - first real consumer.** A program runs on testnet for several days on stage 2. What it finds is fixed here before anything is copied to seven more adapters.

State (TREX-4): the program is the `soak` module (not published). It passes its scenarios on the simulator, and its read-only mode runs against the testnet. **A run of about two hours with orders has been made (below); the days-long one has not.** Each cycle buys (at once, or on a dip or a rise), puts a take and a stop close to the entry, waits, sells what is left, and checks against the exchange's records that nothing stayed open or unsold and that every fill arrived as an event.

First cycle on the testnet (2026-12-22): the pair was refused because the spread (about 0.3%) was wider than the distance of the stop from the purchase price; the program sold at once and left nothing open (R21). The distances are now taken from the purchase and the last price.

Next cycle, with that fix: the pair was accepted, **the stop triggered and filled**, the take ended `EXPIRED` (a cancelled pair ends `CANCELED`), both fills arrived as events and nothing stayed open. It triggered at 35827.57 and sold at 35781.5, 0.13% lower.

Run on the testnet on 2026-12-22, 15:23-17:25 UTC, 43 cycles: 14 closed by the take, 19 by the stop, 9 with the pair refused, 1 never entered. No fill failed to arrive as an event, no order was left open, nothing sellable was left unsold; 9 cycles had partial fills.

- **Refused pairs** (`-2010`, the prices' relationship): in 7 of the 9 the position was then sold below the intended stop, so the price had left the range between reading it and placing the pair. The program sold at once.
- **Stops slipped** by 0.3% (median) and by up to 14.6%: the testnet's book is thin.
- **The result reported by that run understates.** It said -23.5 USDT counting money only; the coins each cycle kept (the fee is taken in the bought coin, and the rest is rounded down to the step) were worth about 14.4 USDT at the sale prices. Fixed since: a cycle's result now includes the coins it kept, at the last price, and the journal names their quantity (`left`).

Found while writing it: the contract has no current price, so a program needs its own source to size an order or set a trigger (`PriceSource` in `soak`). Open question: should `Instruments` offer the last price, or does this stay with market data?
**Stage 4 - Bybit (TREX-5).** Built: `bybit` module, package `spot`, for a Unified Trading Account. The contract suite passes against a fake written from the documentation; public calls, the stream's ping and a refused login were run against the testnet. **Nothing has been run with an account yet.** `protection()` is empty. To confirm with a testnet key: signed reads and writes, event fields for spot, that `marketUnit=baseCoin` holds for conditional orders, `orderFilter` needed to cancel a triggered conditional order.

Shared by the adapters from this stage on: `StreamedOrderEvents`, `Hmac`, and in the test jar `FakeVenueServer`, `SpotRoundTrip`.

**Stage 5 - OKX (TREX-6).** Built: `okx` module, package `spot`, for a trading account in Spot mode. The contract suite passes against a fake; public calls, the stream's ping and a refused login were run against OKX. **Nothing has been run with an account yet.** The official documentation could only be read in part, so the fake encodes these assumptions, to be confirmed with a demo key: the shape of algo order answers (`state`, `ordIdList`), the error code of an algo order that does not exist, `algoClOrdId` and `fillFee` on the `orders` channel, `tgtCcy` on trigger orders, whether a waiting trigger order locks funds. `conditionalLocksFunds` is reported false until known. A post-only order cannot wait for a price (`NotSupportedException`).

Proposed change to the contract, not done: let an exchange name a take and stop pair by one id (leg ids derived from it). Without it OKX's OCO, and probably other exchanges' pairs, cannot be offered.

**Stage 6 - KuCoin (TREX-7).** Built: `kucoin` module (new), high frequency spot endpoints. Plain orders (market, limit, post-only), balances, past trades and the order stream; the contract suite passes against a fake; server time and symbol rules were read from KuCoin. **Nothing has been run with an account** and there is no test network. Assumptions to confirm: wording of the "order does not exist" refusal, pagination of `hf/fills`, `GET /api/v1/hf/orders/{orderId}`. A push of a match carries no fee, so the adapter reads the trade from the list before reporting it.

**Stage 7 - MEXC (TREX-8).** Built: `mexc` module (new). Plain orders, balances, past trades, private stream; the contract suite passes against a fake; server time and symbol rules were read from MEXC. **Nothing has been run with an account** and there is no test network. To confirm: a market buy sized by `quantity` (the documentation only describes it for sales), which field of the order push holds the order id, the signature on the listen key calls. The stream transport now passes binary frames to listeners that ask for them.

**Stage 8 - Bitget (TREX-9).** Built: `bitget` module (new), classic account. Limit orders and market sales, balances, past trades, private stream; the contract suite passes against a fake. **The least verified adapter so far:** Bitget's own pages gave little, so paths and fields come from the ccxt library's source. **Nothing has been run with an account.** Bitget calls the classic account "maintenance only"; a Unified Trading Account adapter may be needed. Shared from this stage: `ReadBack` and `RecentMap`, used by the adapters of stages 4-7 too.

**Stage 9 - Gate (TREX-10).** Built: `gate` module (new), spot account. Limit orders and market sales, balances, past trades, private stream; the contract suite passes against a fake; public calls and a refused key were run against the testnet and the real exchange. **Nothing has been run with an account yet.** To confirm with a testnet key: the signature, the answer to a repeated `text`, `spot.orders` item fields.

**Stage 10 - WhiteBIT (TREX-11).** Built: `whitebit` module, new package `spot` (the older account service is untouched). Market orders in coins both ways, limit orders, stop-market sales and stop-limit orders, balances, past trades, private stream; the contract suite passes against a fake; public calls and a refused key were run against WhiteBIT. **Nothing has been run with an account,** and WhiteBIT has no test network: the first such run uses real money. To confirm then: the trade push (positions from ccxt), whether market orders show on `ordersPending`, the 790-market subscription, whether a waiting stop holds its coins (declared as not).

**Stages 4-10 - one exchange each**, same checklist:

1. instruments and time;
2. signed reads;
3. orders with client id;
4. event stream with reconnect;
5. protection, or its absence in `Capabilities`;
6. contract suite on recorded responses (responses stripped of keys and account data);
7. test environment run where one exists; where none does, smallest real orders, placed by the account owner.

| Stage | Exchange | Why this place |
|---|---|---|
| 4 | Bybit | module and testnet exist, signing close to Binance |
| 5 | OKX | module exists; first passphrase and base64 signing |
| 6 | KuCoin | stops lock no funds; reuses OKX-style signing |
| 7 | MEXC | protobuf stream, no test environment found |
| 8 | Bitget | demo environment, reuses passphrase signing |
| 9 | Gate | SHA512 signing |
| 10 | WhiteBIT | no spot OCO and no test environment found |

The order follows effort and risk; a consumer's need can move an exchange forward, stages 0-3 stay first.

## Tests

- Unit tests per mapper and signer, with the exchanges' published signing examples.
- The contract suite for every adapter and the simulator: same behaviour, same errors.
- `@Tag("testnet")` tests, off by default, keys from the developer's environment, refusing `Environment.PRODUCTION`.

## Keys (for users of the SDK)

Trade permission only, no withdrawals, IP allow-list, a separate sub-account per program: two programs on one balance disturb each other's orders.
