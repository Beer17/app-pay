package org.example;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

class PeyClientTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private final AtomicInteger requestCount = new AtomicInteger();
    private final AtomicInteger responseStatus = new AtomicInteger(201);
    private final AtomicReference<String> authorization = new AtomicReference<>();
    private final AtomicReference<String> requestBody = new AtomicReference<>();
    private final AtomicReference<String> responseBodyOverride = new AtomicReference<>();
    private HttpServer server;
    private URI apiUri;

    @BeforeEach
    void setUp() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/codi/qr", exchange -> {
            requestCount.incrementAndGet();
            authorization.set(exchange.getRequestHeaders().getFirst("Authorization"));
            requestBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            String bodyText = responseBodyOverride.get();
            if (bodyText == null) {
                bodyText = responseStatus.get() == 201
                        ? "{\"id\":\"qr-local-1\",\"qrString\":\"codi://local\",\"qrImage\":\"aW1hZ2U=\"}"
                        : "{\"error\":\"provider response must not be exposed\"}";
            }
            byte[] body = bodyText.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(responseStatus.get(), body.length);
            try (var output = exchange.getResponseBody()) {
                output.write(body);
            }
        });
        server.start();
        apiUri = URI.create("http://127.0.0.1:" + server.getAddress().getPort());
    }

    @AfterEach
    void tearDown() {
        if (server != null) {
            server.stop(0);
        }
    }

    @Test
    void createQrSendsBearerRequestAndReturnsPeyQr() throws Exception {
        PeyClient client = client("test-only-api-key");

        PeyQr qr = client.createQr(new BigDecimal("125.50"), "Venta local", "charge-local-1", 1200, "1234567");

        assertEquals("qr-local-1", qr.id());
        assertEquals("codi://local", qr.qrString());
        assertEquals("aW1hZ2U=", qr.qrImage());
        assertEquals("Bearer test-only-api-key", authorization.get());
        JsonNode sentBody = JSON.readTree(requestBody.get());
        assertEquals(0, new BigDecimal("125.50").compareTo(sentBody.get("amount").decimalValue()));
        assertEquals("Venta local", sentBody.get("concept").asText());
        assertEquals(1200, sentBody.get("expiration").asInt());
        assertEquals("1234567", sentBody.get("numRef").asText());
        assertEquals("charge-local-1", sentBody.get("metadata").get("cobroId").asText());
        assertEquals(1, requestCount.get());
    }

    @Test
    void freeAmountQrIsSentToPeyAsZero() throws Exception {
        PeyClient client = client("test-only-api-key");

        client.createQr(null, "Aportación", "charge-local-free", 600, "7654321");

        JsonNode sentBody = JSON.readTree(requestBody.get());
        assertEquals(0, sentBody.get("amount").decimalValue().compareTo(BigDecimal.ZERO));
        assertEquals("7654321", sentBody.get("numRef").asText());
    }

    @Test
    void missingApiKeyFailsBeforeMakingAnHttpRequest() {
        PeyClient client = client(null);

        ApiException exception = assertThrows(ApiException.class,
                () -> client.createQr(new BigDecimal("1.00"), "Prueba", "charge-local-2", 600, "1234567"));

        assertEquals(503, exception.status());
        assertEquals(0, requestCount.get());
    }

    @Test
    void providerErrorsDoNotLeakResponseOrCredential() {
        responseStatus.set(401);
        PeyClient client = client("test-only-api-key");

        ApiException exception = assertThrows(ApiException.class,
                () -> client.createQr(new BigDecimal("1.00"), "Prueba", "charge-local-3", 600, "1234567"));

        assertEquals(502, exception.status());
        assertFalse(exception.getMessage().contains("test-only-api-key"));
        assertFalse(exception.getMessage().contains("provider response"));
    }

    @Test
    void emptySuccessfulProviderResponseIsReportedAsInvalid() {
        responseBodyOverride.set("");
        PeyClient client = client("test-only-api-key");

        ApiException exception = assertThrows(ApiException.class,
                () -> client.createQr(new BigDecimal("1.00"), "Prueba", "charge-local-4", 600, "1234567"));

        assertEquals(502, exception.status());
        assertEquals("PAYMENT_PROVIDER_INVALID_RESPONSE", exception.code());
    }

    @Test
    void nonTextQrImageIsReportedAsInvalidProviderResponse() {
        responseBodyOverride.set("{\"id\":\"qr-local-1\",\"qrString\":\"codi://local\",\"qrImage\":42}");
        PeyClient client = client("test-only-api-key");

        ApiException exception = assertThrows(ApiException.class,
                () -> client.createQr(new BigDecimal("1.00"), "Prueba", "charge-local-5", 600, "1234567"));

        assertEquals(502, exception.status());
        assertEquals("PAYMENT_PROVIDER_INVALID_RESPONSE", exception.code());
    }

    private PeyClient client(String apiKey) {
        HttpClient httpClient = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();
        return new PeyClient(apiKey, apiUri, httpClient);
    }
}