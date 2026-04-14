package com.exchange.mock;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

public class ExchangeServer {
    private static final Set<String> SUPPORTED_SYMBOLS = Set.of("BTC-USD", "ETH-USD");
    private static final long DEFAULT_FILL_DELAY_MS = 250;

    private final ObjectMapper mapper = new ObjectMapper();
    private final AtomicLong idGenerator = new AtomicLong(1000);
    private final Map<String, Order> orders = new ConcurrentHashMap<>();
    private final Map<String, Long> bookVersion = new ConcurrentHashMap<>();
    private final ScheduledExecutorService scheduler = Executors.newScheduledThreadPool(2);
    private final HttpServer server;
    private final long fillDelayMs;

    public ExchangeServer(int port) throws IOException {
        this(port, Long.parseLong(System.getProperty("exchange.fillDelayMs", String.valueOf(DEFAULT_FILL_DELAY_MS))));
    }

    public ExchangeServer(int port, long fillDelayMs) throws IOException {
        this.server = HttpServer.create(new InetSocketAddress(port), 0);
        this.fillDelayMs = Math.max(0, fillDelayMs);
        this.server.createContext("/orders", this::handleOrders);
        this.server.createContext("/orderbook", this::handleOrderBook);
        this.server.createContext("/market-data", this::handleMarketData);
        this.server.setExecutor(Executors.newCachedThreadPool());
    }

    public void start() {
        server.start();
    }

    public void stop() {
        server.stop(0);
        scheduler.shutdownNow();
    }

    public int getPort() {
        return server.getAddress().getPort();
    }

    private void handleOrders(HttpExchange exchange) throws IOException {
        String method = exchange.getRequestMethod();
        String path = exchange.getRequestURI().getPath();

        if ("POST".equalsIgnoreCase(method) && "/orders".equals(path)) {
            placeOrder(exchange);
            return;
        }

        if ("GET".equalsIgnoreCase(method) && path.startsWith("/orders/")) {
            String orderId = path.substring("/orders/".length());
            Order order = orders.get(orderId);
            if (order == null) {
                sendJson(exchange, 404, Map.of("error", "ORDER_NOT_FOUND", "orderId", orderId));
                return;
            }
            sendJson(exchange, 200, order);
            return;
        }

        sendJson(exchange, 404, Map.of("error", "NOT_FOUND"));
    }

    private void placeOrder(HttpExchange exchange) throws IOException {
        OrderRequest request = mapper.readValue(exchange.getRequestBody(), OrderRequest.class);
        List<String> validationErrors = validateOrder(request);
        if (!validationErrors.isEmpty()) {
            sendJson(exchange, 400, Map.of("error", "VALIDATION_ERROR", "details", validationErrors));
            return;
        }

        String orderId = String.valueOf(idGenerator.incrementAndGet());
        Order order = new Order(
                orderId,
                request.symbol,
                request.side.toUpperCase(),
                request.quantity,
                request.price,
                0.0,
                "NEW",
                Instant.now().toString()
        );
        orders.put(orderId, order);

        scheduler.schedule(() -> {
            Order current = orders.get(orderId);
            if (current != null) {
                current.status = "FILLED";
                current.filledQuantity = current.quantity;
                bumpBookVersion(current.symbol);
            }
        }, fillDelayMs, TimeUnit.MILLISECONDS);

        sendJson(exchange, 201, order);
    }

    private List<String> validateOrder(OrderRequest request) {
        List<String> errors = new ArrayList<>();
        if (request.symbol == null || !SUPPORTED_SYMBOLS.contains(request.symbol)) {
            errors.add("Unsupported symbol");
        }
        if (request.side == null || !(request.side.equalsIgnoreCase("BUY") || request.side.equalsIgnoreCase("SELL"))) {
            errors.add("Side must be BUY or SELL");
        }
        if (request.quantity <= 0) {
            errors.add("Quantity must be > 0");
        }
        if (request.price <= 0) {
            errors.add("Price must be > 0");
        }
        return errors;
    }

    private void handleOrderBook(HttpExchange exchange) throws IOException {
        if (!"GET".equalsIgnoreCase(exchange.getRequestMethod())) {
            sendJson(exchange, 405, Map.of("error", "METHOD_NOT_ALLOWED"));
            return;
        }

        String path = exchange.getRequestURI().getPath();
        if (!path.startsWith("/orderbook/")) {
            sendJson(exchange, 404, Map.of("error", "NOT_FOUND"));
            return;
        }

        String symbol = path.substring("/orderbook/".length());
        if (!SUPPORTED_SYMBOLS.contains(symbol)) {
            sendJson(exchange, 400, Map.of("error", "UNSUPPORTED_SYMBOL", "symbol", symbol));
            return;
        }

        sendJson(exchange, 200, createOrderBook(symbol));
    }

    private void handleMarketData(HttpExchange exchange) throws IOException {
        String path = exchange.getRequestURI().getPath();
        if (!"GET".equalsIgnoreCase(exchange.getRequestMethod()) || !path.endsWith("/stream")) {
            sendJson(exchange, 404, Map.of("error", "NOT_FOUND"));
            return;
        }

        String[] parts = path.split("/");
        if (parts.length != 4 || !"market-data".equals(parts[1])) {
            sendJson(exchange, 404, Map.of("error", "NOT_FOUND"));
            return;
        }

        String symbol = parts[2];
        if (!SUPPORTED_SYMBOLS.contains(symbol)) {
            sendJson(exchange, 400, Map.of("error", "UNSUPPORTED_SYMBOL", "symbol", symbol));
            return;
        }

        exchange.getResponseHeaders().set("Content-Type", "text/event-stream");
        exchange.getResponseHeaders().set("Cache-Control", "no-cache");
        exchange.getResponseHeaders().set("Connection", "keep-alive");
        exchange.sendResponseHeaders(200, 0);

        try (OutputStream body = exchange.getResponseBody()) {
            for (int i = 0; i < 3; i++) {
                String payload = mapper.writeValueAsString(createOrderBook(symbol));
                String event = "event: orderbook\n" + "data: " + payload + "\n\n";
                body.write(event.getBytes(StandardCharsets.UTF_8));
                body.flush();
                sleep(120);
            }
        }
    }

    private void sendJson(HttpExchange exchange, int statusCode, Object data) throws IOException {
        byte[] payload = mapper.writeValueAsBytes(data);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(statusCode, payload.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(payload);
        }
    }

    private OrderBook createOrderBook(String symbol) {
        long version = bookVersion.computeIfAbsent(symbol, ignored -> 1L);
        double mid = symbol.startsWith("BTC") ? 65000.0 : 3000.0;

        List<PriceLevel> bids = List.of(
                new PriceLevel(mid - 10 - version, 1.5),
                new PriceLevel(mid - 15 - version, 2.0)
        );
        List<PriceLevel> asks = List.of(
                new PriceLevel(mid + 10 + version, 1.2),
                new PriceLevel(mid + 20 + version, 1.7)
        );

        return new OrderBook(symbol, version, Instant.now().toString(), bids, asks);
    }

    private void bumpBookVersion(String symbol) {
        bookVersion.merge(symbol, 1L, Long::sum);
    }

    private void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
        }
    }

    public static final class OrderRequest {
        public String symbol;
        public String side;
        public double quantity;
        public double price;
    }

    public static final class Order {
        public String orderId;
        public String symbol;
        public String side;
        public double quantity;
        public double price;
        public double filledQuantity;
        public String status;
        public String createdAt;

        public Order() {
        }

        public Order(String orderId, String symbol, String side, double quantity, double price, double filledQuantity, String status, String createdAt) {
            this.orderId = orderId;
            this.symbol = symbol;
            this.side = side;
            this.quantity = quantity;
            this.price = price;
            this.filledQuantity = filledQuantity;
            this.status = status;
            this.createdAt = createdAt;
        }
    }

    public static final class OrderBook {
        public String symbol;
        public long version;
        public String timestamp;
        public List<PriceLevel> bids;
        public List<PriceLevel> asks;

        public OrderBook() {
        }

        public OrderBook(String symbol, long version, String timestamp, List<PriceLevel> bids, List<PriceLevel> asks) {
            this.symbol = symbol;
            this.version = version;
            this.timestamp = timestamp;
            this.bids = bids;
            this.asks = asks;
        }
    }

    public static final class PriceLevel {
        public double price;
        public double quantity;

        public PriceLevel() {
        }

        public PriceLevel(double price, double quantity) {
            this.price = price;
            this.quantity = quantity;
        }
    }
}
