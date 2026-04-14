package com.exchange.mock;

public class ExchangeApplication {
    public static void main(String[] args) throws Exception {
        int port = Integer.parseInt(System.getProperty("server.port", "8080"));
        ExchangeServer server = new ExchangeServer(port);
        server.start();
        Runtime.getRuntime().addShutdownHook(new Thread(server::stop));
        System.out.printf("Exchange mock started on port %d%n", server.getPort());
    }
}
