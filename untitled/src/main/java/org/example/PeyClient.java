package org.example;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;

final class PeyClient implements PeyGateway {
    private static final URI API_URI = URI.create("https://api.pey.mx");
    private static final ObjectMapper JSON = new ObjectMapper();
    private final String apiKey;
    private final URI apiUri;
    private final HttpClient httpClient;

    PeyClient(String apiKey, URI apiUri, HttpClient httpClient) {
        this.apiKey = apiKey;
        this.apiUri = apiUri;
        this.httpClient = httpClient;
    }

    static PeyClient fromEnvironment() {
        HttpClient httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(10))
                .build();
        return new PeyClient(System.getenv("PEY_API_KEY"), API_URI, httpClient);
    }

    static PeyClient withKey(String apiKey) {
        HttpClient httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(10))
                .build();
        return new PeyClient(apiKey, API_URI, httpClient);
    }

    boolean isUnconfigured() {
        return apiKey == null || apiKey.isBlank();
    }

    @Override
    public PeyQr createQr(BigDecimal amount, String concept, String chargeId, int expirationSeconds, String reference) {
        if (apiKey == null || apiKey.isBlank()) {
            throw new ApiException(503, "PAYMENT_PROVIDER_NOT_CONFIGURED",
                    "El proveedor de pagos no está configurado en el servidor.");
        }

        ObjectNode body = JSON.createObjectNode();
        body.put("amount", amount == null ? BigDecimal.ZERO : amount);
        body.put("concept", concept);
        body.put("expiration", expirationSeconds);
        body.put("numRef", reference);
        body.put("generateImage", true);
        body.putObject("metadata").put("cobroId", chargeId);

        HttpRequest request;
        try {
            request = HttpRequest.newBuilder(apiUri.resolve("/codi/qr"))
                    .timeout(Duration.ofSeconds(20))
                    .header("Authorization", "Bearer " + apiKey)
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(body)))
                    .build();
        } catch (IOException exception) {
            throw new ApiException(502, "PAYMENT_PROVIDER_ERROR", "No se pudo preparar la solicitud de pago.");
        }

        try {
            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != 201) {
                throw new ApiException(response.statusCode() == 429 ? 503 : 502,
                        response.statusCode() == 429 ? "PAYMENT_PROVIDER_RATE_LIMITED" : "PAYMENT_PROVIDER_ERROR",
                        "Pey no pudo crear el código de pago.");
            }
            JsonNode result = JSON.readTree(response.body());
            String id = requiredResponseText(result, "id");
            String qrString = requiredResponseText(result, "qrString");
            JsonNode qrImage = result.get("qrImage");
            if (qrImage != null && !qrImage.isNull() && !qrImage.isTextual()) {
                throw new ApiException(502, "PAYMENT_PROVIDER_INVALID_RESPONSE",
                        "Pey devolvió una respuesta de pago incompleta.");
            }
            return new PeyQr(id, qrString, qrImage == null || qrImage.isNull() ? null : qrImage.asText());
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new ApiException(502, "PAYMENT_PROVIDER_ERROR", "La solicitud a Pey fue interrumpida.");
        } catch (IOException | IllegalArgumentException exception) {
            throw new ApiException(502, "PAYMENT_PROVIDER_ERROR", "No se pudo completar la solicitud a Pey.");
        }
    }

    private static String requiredResponseText(JsonNode response, String property) {
        JsonNode value = response.get(property);
        if (value == null || !value.isTextual() || value.textValue().isBlank()) {
            throw new ApiException(502, "PAYMENT_PROVIDER_INVALID_RESPONSE",
                    "Pey devolvió una respuesta de pago incompleta.");
        }
        return value.textValue();
    }
}