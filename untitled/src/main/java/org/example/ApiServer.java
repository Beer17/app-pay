package org.example;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.util.Arrays;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

final class ApiServer {
    private static final int MAX_BODY_BYTES = 64 * 1024;
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Set<String> DEFAULT_CORS_ORIGINS = Set.of(
            "https://appassets.androidplatform.net", "http://localhost:8080", "http://127.0.0.1:8080");
    private final BackendService service;
    private final Set<String> allowedOrigins;
    private final String peyWebhookSecret;

    ApiServer(Database database) {
        this(database, PeyClient.fromEnvironment(), System.getenv("PEY_WEBHOOK_SECRET"));
    }

    ApiServer(Database database, PeyGateway peyGateway, String peyWebhookSecret) {
        this(database, peyGateway, peyWebhookSecret, System.getenv());
    }

    ApiServer(Database database, PeyGateway peyGateway, String peyWebhookSecret, Map<String, String> environment) {
        service = new BackendService(database, peyGateway, environment);
        this.peyWebhookSecret = peyWebhookSecret;
        String configuredOrigins = environment.get("PAGO_FACIL_CORS_ORIGINS");
        allowedOrigins = configuredOrigins == null
                ? DEFAULT_CORS_ORIGINS
                : Arrays.stream(configuredOrigins.split(","))
                        .map(String::trim)
                        .filter(origin -> !origin.isEmpty() && !"*".equals(origin))
                        .collect(Collectors.toUnmodifiableSet());
    }

    void register(HttpServer server) {
        server.createContext("/api", this::handle);
    }

    private void handle(HttpExchange exchange) throws IOException {
        try {
            prepareHeaders(exchange);
            if ("OPTIONS".equals(exchange.getRequestMethod())) {
                sendEmpty(exchange, 204);
                return;
            }
            dispatch(exchange);
        } catch (ApiException exception) {
            sendError(exchange, exception.status(), exception.code(), exception.getMessage());
        } catch (JsonProcessingException | IllegalArgumentException exception) {
            sendError(exchange, 400, "INVALID_REQUEST", "La solicitud no tiene un formato válido.");
        } catch (SQLException exception) {
            System.err.println("Error interno de base de datos al procesar una solicitud de API.");
            sendError(exchange, 500, "INTERNAL_ERROR", "Ocurrió un error interno.");
        } finally {
            exchange.close();
        }
    }

    private void dispatch(HttpExchange exchange) throws IOException, SQLException {
        String method = exchange.getRequestMethod();
        String path = exchange.getRequestURI().getPath();

        if ("/api/health".equals(path)) {
            requireMethod(method, "GET");
            sendJson(exchange, 200, Map.of("status", "ok"));
            return;
        }
        if ("/api/webhooks/pey".equals(path)) {
            requireMethod(method, "POST");
            byte[] body = readRawBody(exchange);
            Headers headers = exchange.getRequestHeaders();
            String webhookId = headers.getFirst("webhook-id");
            String timestamp  = headers.getFirst("webhook-timestamp");
            String signature  = headers.getFirst("webhook-signature");

            // Intentar primero con el secret global de entorno; si no hay, buscar el del usuario
            // dueño del cobro identificado en el cuerpo del evento.
            String secret = peyWebhookSecret;
            if (secret == null || secret.isBlank()) {
                secret = service.findWebhookSecretForEvent(body);
            }
            if (secret == null || secret.isBlank()) {
                throw new ApiException(503, "WEBHOOK_NOT_CONFIGURED",
                        "La recepción de pagos no está configurada en el servidor.");
            }
            if (!PeyWebhookVerifier.verify(secret, webhookId, timestamp, signature, body)) {
                throw new ApiException(401, "INVALID_WEBHOOK_SIGNATURE", "La firma del webhook no es válida.");
            }
            JsonNode event = JSON.readTree(body);
            boolean processed = service.processPeyWebhook(webhookId, event);
            sendJson(exchange, 200, Map.of("received", true, "processed", processed));
            return;
        }
        if (path.startsWith("/api/public/coupons/")) {
            requireMethod(method, "GET");
            String token = path.substring("/api/public/coupons/".length());
            if (!token.matches("[A-Za-z0-9_-]{20,64}")) {
                throw notFound();
            }
            sendJson(exchange, 200, Map.of("coupon", service.publicCoupon(token)));
            return;
        }
        if ("/api/auth/register".equals(path)) {
            requireMethod(method, "POST");
            JsonNode body = readJson(exchange);
            sendJson(exchange, 201, service.register(
                    text(body, "businessName"), text(body, "fullName"), text(body, "email"), text(body, "password")));
            return;
        }
        if ("/api/auth/login".equals(path)) {
            requireMethod(method, "POST");
            JsonNode body = readJson(exchange);
            sendJson(exchange, 200, service.login(text(body, "email"), text(body, "password")));
            return;
        }
        if ("/api/auth/me".equals(path)) {
            requireMethod(method, "GET");
            sendJson(exchange, 200, Map.of("user", service.user(requireUser(exchange))));
            return;
        }
        if ("/api/auth/logout".equals(path)) {
            requireMethod(method, "POST");
            String token = requireToken(exchange);
            requireUser(exchange);
            service.logout(token);
            sendEmpty(exchange, 204);
            return;
        }
        if ("/api/auth/password".equals(path)) {
            requireMethod(method, "PUT");
            String token = requireToken(exchange);
            String userId = requireMerchantUser(exchange);
            JsonNode body = readJson(exchange);
            service.changePassword(userId, token, text(body, "currentPassword"), text(body, "newPassword"));
            sendEmpty(exchange, 204);
            return;
        }
        if ("/api/config/pey".equals(path)) {
            String userId = requireMerchantUser(exchange);
            if ("GET".equals(method)) {
                sendJson(exchange, 200, service.getUserConfig(userId));
                return;
            }
            if ("PUT".equals(method)) {
                JsonNode body = readJson(exchange);
                String peyApiKey = text(body, "peyApiKey");
                String peyWebhookSecret = text(body, "peyWebhookSecret");
                service.saveUserConfig(userId, peyApiKey, peyWebhookSecret);
                sendJson(exchange, 200, service.getUserConfig(userId));
                return;
            }
            throw methodNotAllowed("GET, PUT");
        }
        if ("/api/accounts".equals(path)) {
            String userId = requireMerchantUser(exchange);
            if ("GET".equals(method)) {
                sendJson(exchange, 200, service.listAccounts(userId));
                return;
            }
            if ("POST".equals(method)) {
                JsonNode body = readJson(exchange);
                sendJson(exchange, 201, Map.of("account", service.createAccount(userId, text(body, "name"))));
                return;
            }
            throw methodNotAllowed("GET, POST");
        }
        if (path.startsWith("/api/accounts/")) {
            String userId = requireMerchantUser(exchange);
            String suffix = path.substring("/api/accounts/".length());
            if (suffix.endsWith("/default") && "PUT".equals(method)) {
                String accountId = suffix.substring(0, suffix.length() - "/default".length());
                if (!accountId.matches("[0-9a-fA-F-]{36}")) {
                    throw notFound();
                }
                service.setDefaultAccount(userId, accountId);
                sendEmpty(exchange, 204);
                return;
            }
            if ("DELETE".equals(method) && suffix.matches("[0-9a-fA-F-]{36}")) {
                service.deleteAccount(userId, suffix);
                sendEmpty(exchange, 204);
                return;
            }
            throw notFound();
        }
        if ("/api/coupons/campaigns".equals(path)) {
            String userId = requireMerchantUser(exchange);
            if ("GET".equals(method)) {
                sendJson(exchange, 200, service.listCouponCampaigns(userId));
                return;
            }
            if ("POST".equals(method)) {
                JsonNode body = readJson(exchange);
                JsonNode discountNode = body.get("discountPercent");
                if (discountNode == null || !discountNode.isNumber()) {
                    throw new ApiException(400, "VALIDATION_ERROR", "El descuento debe ser un porcentaje numérico.");
                }
                int validDays = integer(body, "validDays");
                Map<String, Object> campaign = service.createCouponCampaign(userId, text(body, "title"),
                        text(body, "description"), discountNode.decimalValue(), validDays, text(body, "terms"));
                sendJson(exchange, 201, Map.of("campaign", campaign));
                return;
            }
            throw methodNotAllowed("GET, POST");
        }
        if (path.startsWith("/api/coupons/campaigns/") && path.endsWith("/deactivate")) {
            requireMethod(method, "PUT");
            String campaignId = path.substring("/api/coupons/campaigns/".length(),
                    path.length() - "/deactivate".length());
            if (!campaignId.matches("[0-9a-fA-F-]{36}")) {
                throw notFound();
            }
            service.deactivateCouponCampaign(requireMerchantUser(exchange), campaignId);
            sendEmpty(exchange, 204);
            return;
        }
        if (path.startsWith("/api/coupons/issues/") && path.endsWith("/redeem")) {
            requireMethod(method, "POST");
            String token = path.substring("/api/coupons/issues/".length(), path.length() - "/redeem".length());
            if (!token.matches("[A-Za-z0-9_-]{20,64}")) {
                throw notFound();
            }
            service.redeemCoupon(requireMerchantUser(exchange), token);
            sendEmpty(exchange, 204);
            return;
        }
        if ("/api/premium".equals(path)) {
            requireMethod(method, "GET");
            sendJson(exchange, 200, service.premiumStatus(requireMerchantUser(exchange)));
            return;
        }
        if ("/api/premium/interest".equals(path)) {
            requireMethod(method, "POST");
            String userId = requireMerchantUser(exchange);
            readJson(exchange);
            service.requestPremiumInterest(userId);
            sendJson(exchange, 201, service.premiumStatus(userId));
            return;
        }
        if ("/api/assistant/messages".equals(path)) {
            requireMethod(method, "POST");
            JsonNode body = readJson(exchange);
            sendJson(exchange, 200, service.assistantMessage(requireMerchantUser(exchange), text(body, "message")));
            return;
        }
        if ("/api/reports/daily".equals(path)) {
            requireMethod(method, "GET");
            Map<String, String> query = queryParameters(exchange.getRequestURI().getRawQuery());
            requireOnlyQuery(query, Set.of("date", "timeZone", "accountId"));
            sendJson(exchange, 200, service.dailyReport(requireMerchantUser(exchange), query.get("date"),
                    query.get("timeZone"), query.get("accountId")));
            return;
        }
        if ("/api/charges".equals(path)) {
            String userId = requireMerchantUser(exchange);
            if ("GET".equals(method)) {
                Map<String, String> query = queryParameters(exchange.getRequestURI().getRawQuery());
                requireOnlyQuery(query, Set.of("limit", "offset", "status", "accountId", "search", "from", "to", "timeZone"));
                int[] paging = pagination(query);
                sendJson(exchange, 200, service.listCharges(userId, paging[0], paging[1], query));
                return;
            }
            if ("POST".equals(method)) {
                JsonNode body = readJson(exchange);
                JsonNode amountNode = body.get("amount");
                if (amountNode != null && !amountNode.isNull() && !amountNode.isNumber()) {
                    throw new ApiException(400, "VALIDATION_ERROR", "El monto debe ser un número.");
                }
                java.math.BigDecimal amount = amountNode == null || amountNode.isNull()
                        ? null : amountNode.decimalValue();
                int expirationSeconds = expiration(body.get("expiration"));
                sendJson(exchange, 201, Map.of("charge", service.createCharge(
                        userId, text(body, "concept"), amount, expirationSeconds,
                        text(body, "accountId"), text(body, "campaignId"))));
                return;
            }
            throw methodNotAllowed("GET, POST");
        }
        if (path.startsWith("/api/charges/")) {
            String chargeId = path.substring("/api/charges/".length());
            String userId = requireMerchantUser(exchange);
            if (!chargeId.matches("[0-9a-fA-F-]{36}")) {
                throw notFound();
            }
            if ("GET".equals(method)) {
                Map<String, Object> charge = service.getCharge(userId, chargeId);
                if (charge == null) {
                    throw notFound();
                }
                sendJson(exchange, 200, Map.of("charge", charge));
                return;
            }
            if ("DELETE".equals(method)) {
                boolean cancelled = service.cancelCharge(userId, chargeId);
                if (!cancelled) {
                    throw notFound();
                }
                sendEmpty(exchange, 204);
                return;
            }
            throw methodNotAllowed("GET, DELETE");
        }
        throw notFound();
    }

    private String requireUser(HttpExchange exchange) throws SQLException {
        String userId = service.authenticate(requireToken(exchange));
        if (userId == null) {
            exchange.getResponseHeaders().set("WWW-Authenticate", "Bearer");
            throw new ApiException(401, "UNAUTHENTICATED", "Inicia sesión para continuar.");
        }
        return userId;
    }

    private String requireMerchantUser(HttpExchange exchange) throws SQLException {
        String userId = requireUser(exchange);
        if (service.isDemoAdmin(userId)) {
            throw new ApiException(403, "DEMO_ADMIN_READ_ONLY",
                    "La cuenta demo solo puede consultar las vistas de demostración.");
        }
        return userId;
    }

    private static String requireToken(HttpExchange exchange) {
        String authorization = exchange.getRequestHeaders().getFirst("Authorization");
        if (authorization == null || !authorization.startsWith("Bearer ")) {
            exchange.getResponseHeaders().set("WWW-Authenticate", "Bearer");
            throw new ApiException(401, "UNAUTHENTICATED", "Inicia sesión para continuar.");
        }
        return authorization.substring("Bearer ".length()).trim();
    }

    private static JsonNode readJson(HttpExchange exchange) throws IOException {
        JsonNode body = JSON.readTree(readRawBody(exchange));
        if (body == null || !body.isObject()) {
            throw new ApiException(400, "INVALID_REQUEST", "El cuerpo debe ser un objeto JSON.");
        }
        return body;
    }

    private static byte[] readRawBody(HttpExchange exchange) throws IOException {
        String contentType = exchange.getRequestHeaders().getFirst("Content-Type");
        if (contentType == null || !contentType.toLowerCase().startsWith("application/json")) {
            throw new ApiException(415, "UNSUPPORTED_MEDIA_TYPE", "Envía la solicitud como application/json.");
        }
        byte[] bytes = exchange.getRequestBody().readNBytes(MAX_BODY_BYTES + 1);
        if (bytes.length > MAX_BODY_BYTES) {
            throw new ApiException(413, "REQUEST_TOO_LARGE", "El cuerpo de la solicitud supera el límite permitido.");
        }
        return bytes;
    }

    private static String text(JsonNode body, String property) {
        JsonNode value = body.get(property);
        if (value == null || value.isNull()) {
            return null;
        }
        if (!value.isTextual()) {
            throw new ApiException(400, "VALIDATION_ERROR", "El campo " + property + " debe ser texto.");
        }
        return value.textValue();
    }

    private static int expiration(JsonNode value) {
        if (value == null || value.isNull()) {
            return 600;
        }
        if (!value.isIntegralNumber() || !value.canConvertToInt()) {
            throw new ApiException(400, "VALIDATION_ERROR", "La vigencia debe ser un número entero de segundos.");
        }
        int seconds = value.intValue();
        if (seconds != 0 && (seconds < 360 || seconds > 86_400)) {
            throw new ApiException(400, "VALIDATION_ERROR", "La vigencia debe ser de 6 minutos a 24 horas, o 0.");
        }
        return seconds;
    }

    private static int integer(JsonNode body, String property) {
        JsonNode value = body.get(property);
        if (value == null || !value.isIntegralNumber() || !value.canConvertToInt()) {
            throw new ApiException(400, "VALIDATION_ERROR", "El campo " + property + " debe ser un entero.");
        }
        return value.intValue();
    }

    private static Map<String, String> queryParameters(String rawQuery) {
        Map<String, String> query = new java.util.LinkedHashMap<>();
        if (rawQuery == null || rawQuery.isBlank()) {
            return query;
        }
        try {
            for (String part : rawQuery.split("&")) {
                String[] pair = part.split("=", 2);
                String key = java.net.URLDecoder.decode(pair[0], StandardCharsets.UTF_8);
                String value = pair.length == 2
                        ? java.net.URLDecoder.decode(pair[1], StandardCharsets.UTF_8)
                        : "";
                if (key.isBlank() || query.putIfAbsent(key, value) != null) {
                    throw new IllegalArgumentException("Duplicate query parameter");
                }
            }
        } catch (IllegalArgumentException exception) {
            throw new ApiException(400, "INVALID_QUERY", "Los parámetros de consulta no son válidos.");
        }
        return query;
    }

    private static void requireOnlyQuery(Map<String, String> query, Set<String> allowed) {
        if (!allowed.containsAll(query.keySet())) {
            throw new ApiException(400, "INVALID_QUERY", "La consulta incluye parámetros no admitidos.");
        }
    }

    private static int[] pagination(Map<String, String> query) {
        int limit = 50;
        int offset = 0;
        try {
            if (query.containsKey("limit")) {
                limit = Integer.parseInt(query.get("limit"));
            }
            if (query.containsKey("offset")) {
                offset = Integer.parseInt(query.get("offset"));
            }
        } catch (IllegalArgumentException exception) {
            throw new ApiException(400, "INVALID_PAGINATION", "Los parámetros de paginación no son válidos.");
        }
        if (limit < 1 || limit > 100 || offset < 0 || offset > 1_000_000) {
            throw new ApiException(400, "INVALID_PAGINATION", "Usa limit entre 1 y 100 y offset entre 0 y 1000000.");
        }
        return new int[]{limit, offset};
    }

    private static void requireMethod(String actual, String expected) {
        if (!expected.equals(actual)) {
            throw methodNotAllowed(expected);
        }
    }

    private static ApiException methodNotAllowed(String allowed) {
        return new ApiException(405, "METHOD_NOT_ALLOWED", "Método no permitido. Usa: " + allowed + ".");
    }

    private static ApiException notFound() {
        return new ApiException(404, "NOT_FOUND", "No se encontró el recurso solicitado.");
    }

    private void prepareHeaders(HttpExchange exchange) {
        Headers headers = exchange.getResponseHeaders();
        headers.set("Content-Type", "application/json; charset=utf-8");
        headers.set("Cache-Control", "no-store");
        headers.set("X-Content-Type-Options", "nosniff");
        headers.set("Referrer-Policy", "no-referrer");
        String origin = exchange.getRequestHeaders().getFirst("Origin");
        if (origin != null && allowedOrigins.contains(origin)) {
            headers.set("Access-Control-Allow-Origin", origin);
            headers.set("Access-Control-Allow-Methods", "GET, POST, PUT, DELETE, OPTIONS");
            headers.set("Access-Control-Allow-Headers", "Authorization, Content-Type");
            headers.set("Access-Control-Max-Age", "600");
            headers.set("Vary", "Origin");
        }
    }

    private static void sendJson(HttpExchange exchange, int status, Object body) throws IOException {
        byte[] bytes = JSON.writeValueAsBytes(body);
        exchange.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
    }

    private static void sendError(HttpExchange exchange, int status, String code, String message) throws IOException {
        sendJson(exchange, status, Map.of("error", Map.of("code", code, "message", message)));
    }

    private static void sendEmpty(HttpExchange exchange, int status) throws IOException {
        exchange.sendResponseHeaders(status, -1);
    }
}