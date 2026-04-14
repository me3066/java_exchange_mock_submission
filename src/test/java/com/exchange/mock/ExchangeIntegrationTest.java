package com.exchange.mock;

import io.restassured.RestAssured;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.lessThan;
import static org.hamcrest.Matchers.greaterThan;
import static org.hamcrest.Matchers.notNullValue;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ExchangeIntegrationTest {
    private static ExchangeServer server;

    @BeforeAll
    static void setup() throws Exception {
        server = new ExchangeServer(0);
        server.start();
        RestAssured.baseURI = "http://localhost";
        RestAssured.port = server.getPort();
    }

    @AfterAll
    static void tearDown() {
        server.stop();
    }

    @Test
    void shouldPlaceOrderAndEventuallyMarkAsFilled() {
        String orderId = given()
                .contentType("application/json")
                .body("""
                        {
                          "symbol": "BTC-USD",
                          "side": "BUY",
                          "quantity": 0.5,
                          "price": 65000
                        }
                        """)
                .when()
                .post("/orders")
                .then()
                .statusCode(201)
                .body("orderId", notNullValue())
                .body("status", equalTo("NEW"))
                .extract()
                .path("orderId");

        Awaitility.await()
                .atMost(Duration.ofSeconds(3))
                .pollInterval(Duration.ofMillis(100))
                .untilAsserted(() -> given()
                        .when()
                        .get("/orders/{orderId}", orderId)
                        .then()
                        .statusCode(200)
                        .body("status", equalTo("FILLED"))
                        .body("filledQuantity", equalTo(0.5F)));
    }

    @Test
    void shouldRejectInvalidOrderPayload() {
        given()
                .contentType("application/json")
                .body("""
                        {
                          "symbol": "DOGE-USD",
                          "side": "BUY",
                          "quantity": -1,
                          "price": 0
                        }
                        """)
                .when()
                .post("/orders")
                .then()
                .statusCode(400)
                .body("error", equalTo("VALIDATION_ERROR"))
                .body("details.size()", greaterThan(0));
    }

    @Test
    void shouldReturnNotFoundForUnknownOrderId() {
        given()
                .when()
                .get("/orders/does-not-exist")
                .then()
                .statusCode(404)
                .body("error", equalTo("ORDER_NOT_FOUND"));
    }

    @Test
    void shouldRejectInvalidOrderSide() {
        given()
                .contentType("application/json")
                .body("""
                        {
                          "symbol": "BTC-USD",
                          "side": "HOLD",
                          "quantity": 1,
                          "price": 65000
                        }
                        """)
                .when()
                .post("/orders")
                .then()
                .statusCode(400)
                .body("error", equalTo("VALIDATION_ERROR"));
    }

    @Test
    void shouldReturnOrderBookSnapshotForSymbol() {
        given()
                .when()
                .get("/orderbook/BTC-USD")
                .then()
                .statusCode(200)
                .body("symbol", equalTo("BTC-USD"))
                .body("version", greaterThan(0))
                .body("bids.size()", greaterThan(0))
                .body("asks.size()", greaterThan(0))
                .body("bids[0].price", lessThan(65000F))
                .body("asks[0].price", greaterThan(65000F));
    }

    @Test
    void shouldIncreaseOrderBookVersionAfterTradeFill() {
        int initialVersion = given()
                .when()
                .get("/orderbook/BTC-USD")
                .then()
                .statusCode(200)
                .extract()
                .path("version");

        given()
                .contentType("application/json")
                .body("""
                        {
                          "symbol": "BTC-USD",
                          "side": "BUY",
                          "quantity": 0.1,
                          "price": 65010
                        }
                        """)
                .when()
                .post("/orders")
                .then()
                .statusCode(201);

        Awaitility.await()
                .atMost(Duration.ofSeconds(3))
                .pollInterval(Duration.ofMillis(100))
                .untilAsserted(() -> {
                    int nextVersion = given()
                            .when()
                            .get("/orderbook/BTC-USD")
                            .then()
                            .statusCode(200)
                            .extract()
                            .path("version");

                    assertEquals(initialVersion + 1, nextVersion);
                });
    }

    @Test
    void shouldRejectUnsupportedSymbolForOrderBook() {
        given()
                .when()
                .get("/orderbook/XRP-USD")
                .then()
                .statusCode(400)
                .body("error", equalTo("UNSUPPORTED_SYMBOL"));
    }

    @Test
    void shouldStreamOrderBookEventsOverSse() throws Exception {
        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create("http://localhost:" + server.getPort() + "/market-data/BTC-USD/stream"))
                .GET()
                .build();

        HttpResponse<java.io.InputStream> response = HttpClient.newHttpClient()
                .send(request, HttpResponse.BodyHandlers.ofInputStream());

        assertTrue(response.statusCode() == 200);

        List<String> dataLines = new ArrayList<>();
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(response.body()))) {
            String line;
            while ((line = reader.readLine()) != null) {
                if (line.startsWith("data: ")) {
                    dataLines.add(line);
                }
            }
        }

        assertFalse(dataLines.isEmpty());
        assertTrue(dataLines.get(0).contains("\"symbol\":\"BTC-USD\""));
    }
}
