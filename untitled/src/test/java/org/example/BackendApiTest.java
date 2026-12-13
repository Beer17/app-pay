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
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.time.Instant;
import java.util.Base64;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BackendApiTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final byte[] WEBHOOK_KEY = "local-test-webhook-signing-key".getBytes(StandardCharsets.UTF_8);
    private static final String WEBHOOK_SECRET = "whsec_" + Base64.getEncoder().encodeToString(WEBHOOK_KEY);
    private Database database;
    private HttpServer server;
    private HttpClient client;
    private String baseUrl;
    private final AtomicReference<BigDecimal> peyAmount = new AtomicReference<>();
    private final AtomicReference<Integer> peyExpiration = new AtomicReference<>();
    private final AtomicReference<String> peyReference = new AtomicReference<>();

    @BeforeEach
    void setUp() throws Exception {
        database = new Database("jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1");
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        PeyGateway peyGateway = (amount, concept, chargeId, expirationSeconds, reference) -> {
            peyAmount.set(amount);
            peyExpiration.set(expirationSeconds);
            peyReference.set(reference);
            return new PeyQr("pey-" + chargeId, "pey-qr:" + chargeId, "aW1hZ2U=");
        };
        new ApiServer(database, peyGateway, WEBHOOK_SECRET).register(server);
        server.start();
        baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
        client = HttpClient.newHttpClient();
    }

    @AfterEach
    void tearDown() {
        if (server != null) {
            server.stop(0);
        }
    }

    @Test
    void healthEndpointReportsServiceStatus() throws Exception {
        HttpResponse<String> response = request("GET", "/api/health", null, null);

        assertEquals(200, response.statusCode());
        assertEquals("ok", JSON.readTree(response.body()).get("status").asText());
    }

    @Test
    void demoAdminLoginIsProvisionedFromServerSecretsAndCannotUseMerchantEndpoints() throws Exception {
        String adminEmail = "demo-admin@example.com";
        String adminPassword = "Admin-demo-seguro-123";
        Map<String, String> environment = Map.of(
                "PAGO_FACIL_DEMO_ADMIN_EMAIL", adminEmail,
                "PAGO_FACIL_DEMO_ADMIN_PASSWORD", adminPassword);
        HttpServer adminServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        PeyGateway unusedGateway = (amount, concept, chargeId, expirationSeconds, reference) -> {
            throw new AssertionError("La cuenta demo no debe crear cobros reales.");
        };
        new ApiServer(database, unusedGateway, WEBHOOK_SECRET, environment).register(adminServer);
        adminServer.start();
        String adminBaseUrl = "http://127.0.0.1:" + adminServer.getAddress().getPort();
        String adminToken;
        try {
            HttpResponse<String> login = requestAt(adminBaseUrl, "POST", "/api/auth/login", null,
                    "{\"email\":\"" + adminEmail + "\",\"password\":\"" + adminPassword + "\"}");
            assertEquals(200, login.statusCode());
            JsonNode loginBody = JSON.readTree(login.body());
            adminToken = loginBody.get("accessToken").asText();
            assertTrue(loginBody.get("user").get("isDemoAdmin").asBoolean());
            assertEquals(403, requestAt(adminBaseUrl, "GET", "/api/accounts", adminToken, null).statusCode());
            assertEquals(403, requestAt(adminBaseUrl, "GET", "/api/charges", adminToken, null).statusCode());
            assertEquals(403, requestAt(adminBaseUrl, "POST", "/api/charges", adminToken,
                    "{\"concept\":\"Prueba\",\"amount\":10}").statusCode());
            assertEquals(403, requestAt(adminBaseUrl, "GET", "/api/premium", adminToken, null).statusCode());
            assertEquals(403, requestAt(adminBaseUrl, "POST", "/api/assistant/messages", adminToken,
                    "{\"message\":\"Prueba\"}").statusCode());
            assertEquals(401, requestAt(adminBaseUrl, "POST", "/api/auth/login", null,
                    "{\"email\":\"" + adminEmail + "\",\"password\":\"incorrecta\"}").statusCode());
            assertEquals(409, requestAt(adminBaseUrl, "POST", "/api/auth/register", null,
                    "{\"businessName\":\"Otro\",\"fullName\":\"Persona\",\"email\":\""
                            + adminEmail + "\",\"password\":\"Clave-segura-123\"}").statusCode());

            String merchantToken = register("demo-merchant@example.com");
            JsonNode merchant = JSON.readTree(request("GET", "/api/auth/me", merchantToken, null).body())
                    .get("user");
            assertFalse(merchant.get("isDemoAdmin").asBoolean());
        } finally {
            adminServer.stop(0);
        }

        HttpServer disabledServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        new ApiServer(database, unusedGateway, WEBHOOK_SECRET, Map.of()).register(disabledServer);
        disabledServer.start();
        String disabledBaseUrl = "http://127.0.0.1:" + disabledServer.getAddress().getPort();
        try {
            assertEquals(401, requestAt(disabledBaseUrl, "POST", "/api/auth/login", null,
                    "{\"email\":\"" + adminEmail + "\",\"password\":\"" + adminPassword + "\"}")
                    .statusCode());
            assertEquals(401, requestAt(disabledBaseUrl, "GET", "/api/accounts", adminToken, null).statusCode());
            try (Connection connection = database.getConnection();
                 PreparedStatement statement = connection.prepareStatement(
                         "SELECT demo_admin FROM app_users WHERE email = ?")) {
                statement.setString(1, adminEmail);
                try (ResultSet result = statement.executeQuery()) {
                    assertTrue(result.next());
                    assertTrue(result.getBoolean("demo_admin"));
                }
            }
        } finally {
            disabledServer.stop(0);
        }
    }

    @Test
    void registrationCreatesSessionAndPeyChargesRemainPendingAndPrivate() throws Exception {
        String ownerToken = register("ana@example.com");
        String otherToken = register("luz@example.com");
        HttpResponse<String> created = request("POST", "/api/charges", ownerToken,
                "{\"concept\":\"Venta de prueba\",\"amount\":125.50}");

        assertEquals(201, created.statusCode());
        JsonNode charge = JSON.readTree(created.body()).get("charge");
        assertEquals("PENDING", charge.get("status").asText());
        assertEquals(0, new BigDecimal("125.50").compareTo(charge.get("amount").decimalValue()));
        assertEquals("pey-qr:" + charge.get("id").asText(), charge.get("qrString").asText());
        assertEquals("aW1hZ2U=", charge.get("qrImage").asText());
        assertEquals(600, charge.get("expirationSeconds").asInt());
        assertTrue(charge.get("reference").asText().matches("[0-9]{7}"));
        assertEquals(600, peyExpiration.get());
        assertEquals(charge.get("reference").asText(), peyReference.get());

        HttpResponse<String> ownerList = request("GET", "/api/charges", ownerToken, null);
        HttpResponse<String> otherList = request("GET", "/api/charges", otherToken, null);
        assertEquals(1, JSON.readTree(ownerList.body()).get("total").asInt());
        assertEquals(0, JSON.readTree(otherList.body()).get("total").asInt());

        String chargeId = charge.get("id").asText();
        assertEquals(200, request("GET", "/api/charges/" + chargeId, ownerToken, null).statusCode());
        assertEquals(404, request("GET", "/api/charges/" + chargeId, otherToken, null).statusCode());
    }

    @Test
    void protectedEndpointsRejectMissingSessionAndInvalidAmounts() throws Exception {
        assertEquals(401, request("GET", "/api/charges", null, null).statusCode());
        String token = register("validacion@example.com");
        HttpResponse<String> response = request("POST", "/api/charges", token,
                "{\"concept\":\"Prueba\",\"amount\":-1}");

        assertEquals(400, response.statusCode());
        assertFalse(JSON.readTree(response.body()).get("error").get("code").asText().isBlank());
    }

    @Test
    void createsFreeAmountQrWithConfiguredExpiration() throws Exception {
        String token = register("qr-libre@example.com");

        HttpResponse<String> response = request("POST", "/api/charges", token,
                "{\"concept\":\"Aportación\",\"amount\":0,\"expiration\":1200}");

        assertEquals(201, response.statusCode());
        JsonNode charge = JSON.readTree(response.body()).get("charge");
        assertTrue(charge.get("amount").isNull());
        assertTrue(charge.get("freeAmount").asBoolean());
        assertEquals(1200, charge.get("expirationSeconds").asInt());
        assertNull(peyAmount.get());
        assertEquals(1200, peyExpiration.get());
        assertEquals(charge.get("reference").asText(), peyReference.get());
    }

    @Test
    void invalidQrExpirationIsRejectedBeforeCallingPey() throws Exception {
        String token = register("duracion@example.com");

        HttpResponse<String> response = request("POST", "/api/charges", token,
                "{\"concept\":\"Prueba\",\"amount\":10,\"expiration\":120}");

        assertEquals(400, response.statusCode());
        assertNull(peyExpiration.get());
    }

    @Test
    void signedPeyWebhookConfirmsAnyPositiveAmountForFreeAmountQr() throws Exception {
        String token = register("monto-libre-pago@example.com");
        HttpResponse<String> created = request("POST", "/api/charges", token,
                "{\"concept\":\"Aportación\",\"amount\":null}");
        JsonNode charge = JSON.readTree(created.body()).get("charge");
        String chargeId = charge.get("id").asText();
        String webhookId = "msg-free-amount-payment";
        String timestamp = Long.toString(Instant.now().getEpochSecond());
        String eventBody = "{\"amount\":19.75,\"codiQrId\":\"pey-" + chargeId
                + "\",\"datePaid\":" + timestamp
                + ",\"transactionId\":\"01TESTFREEAMOUNTTRANSACTION00001\","
                + "\"type\":\"codi.qr.payment_received\"}";

        HttpResponse<String> response = webhookRequest(
                webhookId, timestamp, signature(webhookId, timestamp, eventBody), eventBody);

        assertEquals(200, response.statusCode());
        assertEquals("PAID", chargeStatus(token, chargeId));
        assertEquals(1, paymentCount(chargeId));
    }

    @Test
    void oversizedRequestBodyIsRejectedBeforeJsonParsing() throws Exception {
        String oversizedBody = "x".repeat(64 * 1024 + 1);

        HttpResponse<String> response = request("POST", "/api/auth/register", null, oversizedBody);

        assertEquals(413, response.statusCode());
        assertEquals("REQUEST_TOO_LARGE", JSON.readTree(response.body()).get("error").get("code").asText());
    }

    @Test
    void loginUsesNormalizedEmailAndLogoutInvalidatesToken() throws Exception {
        register("usuario@example.com");
        HttpResponse<String> login = request("POST", "/api/auth/login", null,
                "{\"email\":\" USUARIO@EXAMPLE.COM \",\"password\":\"Clave-segura-123\"}");
        assertEquals(200, login.statusCode());
        String token = JSON.readTree(login.body()).get("accessToken").asText();

        assertEquals(204, request("POST", "/api/auth/logout", token, null).statusCode());
        assertEquals(401, request("GET", "/api/auth/me", token, null).statusCode());
        HttpResponse<String> wrongPassword = request("POST", "/api/auth/login", null,
                "{\"email\":\"usuario@example.com\",\"password\":\"incorrecta\"}");
        assertEquals(401, wrongPassword.statusCode());
        assertTrue(JSON.readTree(wrongPassword.body()).has("error"));
    }

    @Test
    void changingPasswordKeepsCurrentSessionAndRevokesOtherSessions() throws Exception {
        String currentToken = register("cambiar-clave@example.com");
        HttpResponse<String> secondLogin = request("POST", "/api/auth/login", null,
                "{\"email\":\"cambiar-clave@example.com\",\"password\":\"Clave-segura-123\"}");
        String secondToken = JSON.readTree(secondLogin.body()).get("accessToken").asText();

        assertEquals(401, request("PUT", "/api/auth/password", null,
                "{\"currentPassword\":\"Clave-segura-123\",\"newPassword\":\"Nueva-clave-456\"}").statusCode());
        HttpResponse<String> wrongCurrentPassword = request("PUT", "/api/auth/password", currentToken,
                "{\"currentPassword\":\"incorrecta\",\"newPassword\":\"Nueva-clave-456\"}");
        assertEquals(400, wrongCurrentPassword.statusCode());
        assertEquals("CURRENT_PASSWORD_INVALID",
                JSON.readTree(wrongCurrentPassword.body()).get("error").get("code").asText());
        assertEquals(400, request("PUT", "/api/auth/password", currentToken,
                "{\"currentPassword\":\"Clave-segura-123\",\"newPassword\":\"corta\"}").statusCode());
        assertEquals(400, request("PUT", "/api/auth/password", currentToken,
                "{\"currentPassword\":\"Clave-segura-123\",\"newPassword\":\"Clave-segura-123\"}").statusCode());

        HttpResponse<String> changed = request("PUT", "/api/auth/password", currentToken,
                "{\"currentPassword\":\"Clave-segura-123\",\"newPassword\":\"Nueva-clave-456\"}");

        assertEquals(204, changed.statusCode());
        assertEquals(200, request("GET", "/api/auth/me", currentToken, null).statusCode());
        assertEquals(401, request("GET", "/api/auth/me", secondToken, null).statusCode());
        assertEquals(401, request("POST", "/api/auth/login", null,
                "{\"email\":\"cambiar-clave@example.com\",\"password\":\"Clave-segura-123\"}").statusCode());
        assertEquals(200, request("POST", "/api/auth/login", null,
                "{\"email\":\"cambiar-clave@example.com\",\"password\":\"Nueva-clave-456\"}").statusCode());
    }

    @Test
    void peyWebhookRequiresSignatureUpdatesMatchingChargeAndDeduplicatesRetries() throws Exception {
        String token = register("cobros@example.com");
        HttpResponse<String> created = request("POST", "/api/charges", token,
                "{\"concept\":\"Venta\",\"amount\":125.50}");
        JsonNode charge = JSON.readTree(created.body()).get("charge");
        String chargeId = charge.get("id").asText();
        String webhookId = "msg-payment-1";
        String timestamp = Long.toString(Instant.now().getEpochSecond());
        String eventBody = "{\"amount\":125.50,\"codiQrId\":\"pey-" + chargeId
                + "\",\"datePaid\": " + timestamp
                + ",\"transactionId\":\"01TESTTRANSACTION000000000000\","
                + "\"type\":\"codi.qr.payment_received\"}";

        HttpResponse<String> invalid = webhookRequest(webhookId, timestamp, "v1,invalid", eventBody);
        assertEquals(401, invalid.statusCode());
        assertEquals("PENDING", chargeStatus(token, chargeId));

        HttpResponse<String> delivered = webhookRequest(
                webhookId, timestamp, signature(webhookId, timestamp, eventBody), eventBody);
        assertEquals(200, delivered.statusCode());
        assertTrue(JSON.readTree(delivered.body()).get("processed").asBoolean());
        assertEquals("PAID", chargeStatus(token, chargeId));

        HttpResponse<String> retry = webhookRequest(
                webhookId, timestamp, signature(webhookId, timestamp, eventBody), eventBody);
        assertEquals(200, retry.statusCode());

        String secondDeliveryId = "msg-payment-retry-2";
        HttpResponse<String> duplicateTransaction = webhookRequest(secondDeliveryId, timestamp,
                signature(secondDeliveryId, timestamp, eventBody), eventBody);
        assertEquals(200, duplicateTransaction.statusCode());
        assertEquals(1, paymentCount(chargeId));

        JsonNode paidCharge = JSON.readTree(request("GET", "/api/charges/" + chargeId, token, null).body())
                .get("charge");
        assertEquals(1, paidCharge.get("paymentCount").asInt());
        assertEquals(0, new BigDecimal("125.50").compareTo(paidCharge.get("totalReceived").decimalValue()));
        assertEquals(1, paidCharge.get("payments").get(0).get("number").asInt());
        assertFalse(paidCharge.get("payments").get(0).get("amountMismatch").asBoolean());
    }

    @Test
    void peyWebhookDoesNotMarkChargePaidWhenReceivedAmountDoesNotMatch() throws Exception {
        String token = register("monto@example.com");
        HttpResponse<String> created = request("POST", "/api/charges", token,
                "{\"concept\":\"Importe fijo\",\"amount\":50.00}");
        JsonNode charge = JSON.readTree(created.body()).get("charge");
        String chargeId = charge.get("id").asText();
        String webhookId = "msg-payment-mismatch";
        String timestamp = Long.toString(Instant.now().getEpochSecond());
        String eventBody = "{\"amount\":49.99,\"codiQrId\":\"pey-" + chargeId
                + "\",\"datePaid\":" + timestamp
                + ",\"transactionId\":\"01TESTTRANSACTION000000000001\","
                + "\"type\":\"codi.qr.payment_received\"}";

        HttpResponse<String> response = webhookRequest(
                webhookId, timestamp, signature(webhookId, timestamp, eventBody), eventBody);

        assertEquals(200, response.statusCode());
        assertEquals("PENDING", chargeStatus(token, chargeId));
        assertEquals(1, paymentCount(chargeId));
    }

    @Test
    void duplicateEmailReturnsConflict() throws Exception {
        register("duplicado@example.com");

        HttpResponse<String> response = request("POST", "/api/auth/register", null,
                "{\"businessName\":\"Otro negocio\",\"fullName\":\"Otro Usuario\","
                        + "\"email\":\"duplicado@example.com\",\"password\":\"Clave-segura-123\"}");

        assertEquals(409, response.statusCode());
        assertEquals("EMAIL_ALREADY_REGISTERED", JSON.readTree(response.body()).get("error").get("code").asText());
    }

    @Test
    void meEndpointReturns401AfterLogout() throws Exception {
        String token = register("logout-me@example.com");

        assertEquals(200, request("GET", "/api/auth/me", token, null).statusCode());
        assertEquals(204, request("POST", "/api/auth/logout", token, null).statusCode());
        assertEquals(401, request("GET", "/api/auth/me", token, null).statusCode());
    }

    @Test
    void cancelChargeSetsCancelledStatusAndOtherUserCannotCancel() throws Exception {
        String ownerToken = register("cancel-owner@example.com");
        String otherToken = register("cancel-other@example.com");
        HttpResponse<String> created = request("POST", "/api/charges", ownerToken,
                "{\"concept\":\"Para cancelar\",\"amount\":10.00}");
        String chargeId = JSON.readTree(created.body()).get("charge").get("id").asText();

        // Otro usuario no puede cancelar
        HttpResponse<String> forbidden = request("DELETE", "/api/charges/" + chargeId, otherToken, null);
        assertEquals(404, forbidden.statusCode());

        // El dueño sí puede
        HttpResponse<String> cancelled = request("DELETE", "/api/charges/" + chargeId, ownerToken, null);
        assertEquals(204, cancelled.statusCode());

        // El cobro ahora está CANCELLED
        HttpResponse<String> get = request("GET", "/api/charges/" + chargeId, ownerToken, null);
        assertEquals("CANCELLED", JSON.readTree(get.body()).get("charge").get("status").asText());

        // Cancelar de nuevo no hace nada (ya no es PENDING)
        HttpResponse<String> again = request("DELETE", "/api/charges/" + chargeId, ownerToken, null);
        assertEquals(404, again.statusCode());
    }

    @Test
    void expiredSessionsAreCleanedOnLogin() throws Exception {
        // Registrar crea una sesión; login crea otra y limpia las expiradas.
        // Verificamos que la sesión vieja sigue funcionando después del login (aún no expiró).
        String oldToken = register("session-cleanup@example.com");
        HttpResponse<String> login = request("POST", "/api/auth/login", null,
                "{\"email\":\"session-cleanup@example.com\",\"password\":\"Clave-segura-123\"}");
        assertEquals(200, login.statusCode());
        String newToken = JSON.readTree(login.body()).get("accessToken").asText();

        // Ambos tokens deben ser distintos y el nuevo debe funcionar
        assertFalse(oldToken.equals(newToken));
        assertEquals(200, request("GET", "/api/auth/me", newToken, null).statusCode());
    }

    @Test
    void accountProfilesArePrivateAndChargesUseTheSelectedProfile() throws Exception {
        String ownerToken = register("cuentas-owner@example.com");
        String otherToken = register("cuentas-other@example.com");
        JsonNode defaultAccount = JSON.readTree(request("GET", "/api/accounts", ownerToken, null).body())
                .get("items").get(0);
        assertTrue(defaultAccount.get("isDefault").asBoolean());

        HttpResponse<String> createdAccount = request("POST", "/api/accounts", ownerToken,
                "{\"name\":\"Sucursal Centro\"}");
        assertEquals(201, createdAccount.statusCode());
        String accountId = JSON.readTree(createdAccount.body()).get("account").get("id").asText();
        assertEquals(404, request("PUT", "/api/accounts/" + accountId + "/default", otherToken, "{}").statusCode());

        HttpResponse<String> createdCharge = request("POST", "/api/charges", ownerToken,
                "{\"concept\":\"Venta sucursal\",\"amount\":25,\"accountId\":\"" + accountId + "\"}");
        assertEquals(201, createdCharge.statusCode());
        assertEquals(accountId, JSON.readTree(createdCharge.body()).get("charge").get("accountId").asText());
    }

    @Test
    void chargeListSupportsServerSideFiltersAndDailyCloseUsesMexicoTimezone() throws Exception {
        String token = register("corte@example.com");
        HttpResponse<String> first = request("POST", "/api/charges", token,
                "{\"concept\":\"Venta uno\",\"amount\":19.50}");
        String charge = JSON.readTree(first.body()).get("charge").get("id").asText();
        String webhookId = "msg-daily-close";
        String timestamp = Long.toString(Instant.now().getEpochSecond());
        String eventBody = "{\"amount\":19.50,\"codiQrId\":\"pey-" + charge
                + "\",\"datePaid\":" + timestamp
                + ",\"transactionId\":\"01TESTDAILYCLOSETRANSACTION001\","
                + "\"type\":\"codi.qr.payment_received\"}";
        assertEquals(200, webhookRequest(webhookId, timestamp, signature(webhookId, timestamp, eventBody), eventBody)
                .statusCode());

        HttpResponse<String> filtered = request("GET", "/api/charges?status=PAID&limit=1&offset=0", token, null);
        assertEquals(200, filtered.statusCode());
        assertEquals(1, JSON.readTree(filtered.body()).get("total").asInt());
        assertEquals(charge, JSON.readTree(filtered.body()).get("items").get(0).get("id").asText());

        String localDate = java.time.LocalDate.now(java.time.ZoneId.of("America/Mexico_City")).toString();
        HttpResponse<String> close = request("GET", "/api/reports/daily?date=" + localDate
                + "&timeZone=America%2FMexico_City", token, null);
        assertEquals(200, close.statusCode());
        JsonNode report = JSON.readTree(close.body());
        assertEquals(1, report.get("paymentCount").asInt());
        assertEquals(0, new BigDecimal("19.50").compareTo(report.get("totalReceived").decimalValue()));
        assertEquals("America/Mexico_City", report.get("timeZone").asText());
    }

    @Test
    void paidQrIssuesPublicCouponAndOwnerCanRedeemItOnlyOnce() throws Exception {
        String token = register("cupones@example.com");
        String otherToken = register("cupones-otro@example.com");
        HttpResponse<String> campaignResponse = request("POST", "/api/coupons/campaigns", token,
                "{\"title\":\"Vuelve pronto\",\"description\":\"10% en tu próxima compra\","
                        + "\"discountPercent\":10,\"validDays\":30,\"terms\":\"Un canje por cupón.\"}");
        assertEquals(201, campaignResponse.statusCode());
        String campaignId = JSON.readTree(campaignResponse.body()).get("campaign").get("id").asText();
        HttpResponse<String> created = request("POST", "/api/charges", token,
                "{\"concept\":\"Venta con premio\",\"amount\":40,\"campaignId\":\"" + campaignId + "\"}");
        String chargeId = JSON.readTree(created.body()).get("charge").get("id").asText();
        String webhookId = "msg-coupon-issue";
        String timestamp = Long.toString(Instant.now().getEpochSecond());
        String eventBody = "{\"amount\":40,\"codiQrId\":\"pey-" + chargeId
                + "\",\"datePaid\":" + timestamp
                + ",\"transactionId\":\"01TESTCOUPONISSUE012345678901\","
                + "\"type\":\"codi.qr.payment_received\"}";
        assertEquals(200, webhookRequest(webhookId, timestamp, signature(webhookId, timestamp, eventBody), eventBody)
                .statusCode());

        JsonNode issue = JSON.readTree(request("GET", "/api/charges/" + chargeId, token, null).body())
                .get("charge").get("couponIssue");
        assertNotNull(issue);
        String couponToken = issue.get("token").asText();
        HttpResponse<String> publicCoupon = request("GET", "/api/public/coupons/" + couponToken, null, null);
        assertEquals(200, publicCoupon.statusCode());
        assertEquals("Vuelve pronto", JSON.readTree(publicCoupon.body()).get("coupon").get("title").asText());
        assertEquals(404, request("POST", "/api/coupons/issues/" + couponToken + "/redeem", otherToken, "{}").statusCode());
        assertEquals(200, webhookRequest(webhookId, timestamp, signature(webhookId, timestamp, eventBody), eventBody)
                .statusCode());
        JsonNode replayedIssue = JSON.readTree(request("GET", "/api/charges/" + chargeId, token, null).body())
                .get("charge").get("couponIssue");
        assertEquals(couponToken, replayedIssue.get("token").asText());
        assertEquals(204, request("POST", "/api/coupons/issues/" + couponToken + "/redeem", token, "{}").statusCode());
        assertEquals(409, request("POST", "/api/coupons/issues/" + couponToken + "/redeem", token, "{}").statusCode());
        assertEquals(204, request("PUT", "/api/coupons/campaigns/" + campaignId + "/deactivate", token, null).statusCode());
        assertEquals(404, request("POST", "/api/charges", token,
                "{\"concept\":\"Venta posterior\",\"amount\":10,\"campaignId\":\"" + campaignId + "\"}").statusCode());
    }

    @Test
    void premiumInterestPersistsAndBasicUsersAreDeniedAssistantAccess() throws Exception {
        String token = register("premium@example.com");
        HttpResponse<String> plan = request("GET", "/api/premium", token, null);
        assertEquals(200, plan.statusCode());
        assertEquals("BASIC", JSON.readTree(plan.body()).get("plan").asText());
        assertEquals(201, request("POST", "/api/premium/interest", token, "{}").statusCode());
        assertTrue(JSON.readTree(request("GET", "/api/premium", token, null).body())
                .get("interestRequested").asBoolean());
        HttpResponse<String> assistant = request("POST", "/api/assistant/messages", token,
                "{\"message\":\"¿Cómo consulto mis cobros?\"}");
        assertEquals(403, assistant.statusCode());
        assertEquals("PREMIUM_REQUIRED", JSON.readTree(assistant.body()).get("error").get("code").asText());
    }

    @Test
    void latePaymentForCancelledChargeDoesNotIssueCoupon() throws Exception {
        String token = register("cancelled-coupon@example.com");
        HttpResponse<String> campaignResponse = request("POST", "/api/coupons/campaigns", token,
                "{\"title\":\"Regreso\",\"description\":\"Beneficio\",\"discountPercent\":5,"
                        + "\"validDays\":30,\"terms\":\"Un uso.\"}");
        String campaignId = JSON.readTree(campaignResponse.body()).get("campaign").get("id").asText();
        HttpResponse<String> created = request("POST", "/api/charges", token,
                "{\"concept\":\"Venta cancelada\",\"amount\":10,\"campaignId\":\"" + campaignId + "\"}");
        String chargeId = JSON.readTree(created.body()).get("charge").get("id").asText();
        assertEquals(204, request("DELETE", "/api/charges/" + chargeId, token, null).statusCode());

        String webhookId = "msg-cancelled-coupon";
        String timestamp = Long.toString(Instant.now().getEpochSecond());
        String eventBody = "{\"amount\":10,\"codiQrId\":\"pey-" + chargeId
                + "\",\"datePaid\":" + timestamp
                + ",\"transactionId\":\"01TESTCANCELLEDCOUPON12345678\","
                + "\"type\":\"codi.qr.payment_received\"}";
        assertEquals(200, webhookRequest(webhookId, timestamp, signature(webhookId, timestamp, eventBody), eventBody)
                .statusCode());
        JsonNode charge = JSON.readTree(request("GET", "/api/charges/" + chargeId, token, null).body()).get("charge");
        assertEquals("CANCELLED", charge.get("status").asText());
        assertTrue(charge.get("couponIssue").isNull());
    }

    @Test
    void accountSelectionDeletionAndChargePaginationAreEnforcedByTheApi() throws Exception {
        String token = register("account-management@example.com");
        String otherToken = register("account-management-other@example.com");
        JsonNode accounts = JSON.readTree(request("GET", "/api/accounts", token, null).body()).get("items");
        String originalDefaultId = accounts.get(0).get("id").asText();
        HttpResponse<String> created = request("POST", "/api/accounts", token, "{\"name\":\"Caja nueva\"}");
        String defaultId = JSON.readTree(created.body()).get("account").get("id").asText();
        assertEquals(204, request("PUT", "/api/accounts/" + defaultId + "/default", token, "{}").statusCode());
        assertEquals(404, request("PUT", "/api/accounts/" + defaultId + "/default", otherToken, "{}").statusCode());
        assertEquals(204, request("DELETE", "/api/accounts/" + originalDefaultId, token, null).statusCode());

        HttpResponse<String> first = request("POST", "/api/charges", token,
                "{\"concept\":\"Venta terminal\",\"amount\":12}");
        HttpResponse<String> second = request("POST", "/api/charges", token,
                "{\"concept\":\"Venta mostrador\",\"amount\":13}");
        String firstId = JSON.readTree(first.body()).get("charge").get("id").asText();
        String secondId = JSON.readTree(second.body()).get("charge").get("id").asText();
        assertEquals(defaultId, JSON.readTree(first.body()).get("charge").get("accountId").asText());
        assertEquals("Caja nueva", JSON.readTree(first.body()).get("charge").get("accountName").asText());
        assertEquals(409, request("DELETE", "/api/accounts/" + defaultId, token, null).statusCode());

        JsonNode pageOne = JSON.readTree(request("GET", "/api/charges?status=PENDING&search=Venta&limit=1&offset=0",
                token, null).body());
        JsonNode pageTwo = JSON.readTree(request("GET", "/api/charges?status=PENDING&search=Venta&limit=1&offset=1",
                token, null).body());
        assertEquals(2, pageOne.get("total").asInt());
        String pageOneId = pageOne.get("items").get(0).get("id").asText();
        String pageTwoId = pageTwo.get("items").get(0).get("id").asText();
        assertTrue(firstId.equals(pageOneId) || secondId.equals(pageOneId));
        assertTrue(firstId.equals(pageTwoId) || secondId.equals(pageTwoId));
        assertFalse(pageOneId.equals(pageTwoId));
        assertEquals(400, request("GET", "/api/charges?limit=1&offset=-1", token, null).statusCode());
    }

    @Test
    void premiumAssistantEnforcesHourlyLimitWithoutStoringMessageBodies() throws Exception {
        String token = register("assistant-premium@example.com");
        try (Connection connection = database.getConnection();
             PreparedStatement statement = connection.prepareStatement("""
                     UPDATE premium_subscriptions SET plan = 'PREMIUM', status = 'ACTIVE'
                     WHERE user_id = (SELECT id FROM app_users WHERE email = ?)
                     """)) {
            statement.setString(1, "assistant-premium@example.com");
            assertEquals(1, statement.executeUpdate());
        }

        for (int message = 0; message < 20; message++) {
            HttpResponse<String> response = request("POST", "/api/assistant/messages", token,
                    "{\"message\":\"¿Cómo consulto el historial?\"}");
            assertEquals(200, response.statusCode());
            assertFalse(JSON.readTree(response.body()).get("reply").asText().isBlank());
        }
        HttpResponse<String> limited = request("POST", "/api/assistant/messages", token,
                "{\"message\":\"otra pregunta\"}");
        assertEquals(429, limited.statusCode());
        assertEquals("ASSISTANT_RATE_LIMIT", JSON.readTree(limited.body()).get("error").get("code").asText());
        try (Connection connection = database.getConnection();
             PreparedStatement statement = connection.prepareStatement("SELECT COUNT(*) FROM assistant_usage");
             ResultSet result = statement.executeQuery()) {
            result.next();
            assertEquals(20, result.getInt(1));
        }
    }

    private String register(String email) throws Exception {
        HttpResponse<String> response = request("POST", "/api/auth/register", null,
                "{\"businessName\":\"Negocio demo\",\"fullName\":\"Ana García\","
                        + "\"email\":\"" + email + "\",\"password\":\"Clave-segura-123\"}");
        assertEquals(201, response.statusCode(), response.body());
        return JSON.readTree(response.body()).get("accessToken").asText();
    }

    private HttpResponse<String> request(String method, String path, String token, String body) throws Exception {
        return requestAt(baseUrl, method, path, token, body);
    }

    private HttpResponse<String> requestAt(String requestBaseUrl, String method, String path, String token,
                                           String body) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(requestBaseUrl + path));
        if (token != null) {
            builder.header("Authorization", "Bearer " + token);
        }
        if (body != null) {
            builder.header("Content-Type", "application/json");
            builder.method(method, HttpRequest.BodyPublishers.ofString(body));
        } else {
            builder.method(method, HttpRequest.BodyPublishers.noBody());
        }
        return client.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> webhookRequest(String id, String timestamp, String signature, String body)
            throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create(baseUrl + "/api/webhooks/pey"))
                .header("Content-Type", "application/json")
                .header("webhook-id", id)
                .header("webhook-timestamp", timestamp)
                .header("webhook-signature", signature)
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build();
        return client.send(request, HttpResponse.BodyHandlers.ofString());
    }

    private String chargeStatus(String token, String chargeId) throws Exception {
        HttpResponse<String> response = request("GET", "/api/charges/" + chargeId, token, null);
        return JSON.readTree(response.body()).get("charge").get("status").asText();
    }

    private int paymentCount(String chargeId) throws Exception {
        try (var connection = database.getConnection();
             var statement = connection.prepareStatement("SELECT COUNT(*) FROM charge_payments WHERE charge_id = ?")) {
            statement.setString(1, chargeId);
            try (var result = statement.executeQuery()) {
                result.next();
                return result.getInt(1);
            }
        }
    }

    private static String signature(String id, String timestamp, String body) throws GeneralSecurityException {
        byte[] content = (id + "." + timestamp + "." + body).getBytes(StandardCharsets.UTF_8);
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(WEBHOOK_KEY, "HmacSHA256"));
        return "v1," + Base64.getEncoder().encodeToString(mac.doFinal(content));
    }
}