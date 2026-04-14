# Exchange Mock (Java)

Small Java project that mocks a crypto exchange API and includes integration tests.

## What it does

- `POST /orders` creates an order and returns it with status `NEW`
- `GET /orders/{orderId}` returns the latest order state
- orders are updated to `FILLED` asynchronously after a short delay
- `GET /orderbook/{symbol}` returns a simple order book snapshot
- `GET /market-data/{symbol}/stream` returns SSE order book events

Supported symbols: `BTC-USD`, `ETH-USD`

## Why I built it this way

- I used Java `HttpServer` to keep things lightweight and easy to run
- in-memory state keeps tests fast and deterministic
- REST covers order actions, and SSE covers streaming updates

## Test coverage

Integration tests check:

- placing an order and waiting for async fill
- invalid payload handling (`400`)
- unknown order ID handling (`404`)
- order book response structure and basic price sanity checks
- SSE stream returns data events
- order book version increments after a fill

## Known limitations

- no persistence (everything is in memory)
- no real matching engine (fill is simulated by timer)
- SSE sends a few events then closes (enough for test coverage)

## Build and run

Requirements:

- JDK 17+
- Maven 3.9+

Run tests:

```bash
mvn clean test
```

Run server:

```bash
mvn exec:java
```

Optional:

```bash
mvn exec:java -Dserver.port=9090
mvn exec:java -Dexchange.fillDelayMs=600
```

## Quick API examples

Create order:

```bash
curl -X POST http://localhost:8080/orders \
  -H "Content-Type: application/json" \
  -d "{\"symbol\":\"BTC-USD\",\"side\":\"BUY\",\"quantity\":0.5,\"price\":65000}"
```

Get order:

```bash
curl http://localhost:8080/orders/1001
```

Get order book:

```bash
curl http://localhost:8080/orderbook/BTC-USD
```

SSE stream:

```bash
curl http://localhost:8080/market-data/BTC-USD/stream
```
