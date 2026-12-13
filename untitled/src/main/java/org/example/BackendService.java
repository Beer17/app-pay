package org.example;

import com.fasterxml.jackson.databind.JsonNode;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.format.DateTimeParseException;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;

import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;

final class BackendService {
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final Pattern EMAIL_PATTERN = Pattern.compile("^[^\\s@]+@[^\\s@]+\\.[^\\s@]+$");
    private static final BigDecimal MAX_AMOUNT = new BigDecimal("999999.99");
    private static final int SESSION_HOURS = 12;
    private static final String DUMMY_PASSWORD_HASH = PasswordHasher.hash("not-a-real-password");
    private final Database database;
    private final PeyGateway peyGateway;
    private final String demoAdminEmail;

    BackendService(Database database) {
        this(database, PeyClient.fromEnvironment());
    }

    BackendService(Database database, PeyGateway peyGateway) {
        this(database, peyGateway, System.getenv());
    }

    BackendService(Database database, PeyGateway peyGateway, Map<String, String> environment) {
        this.database = database;
        this.peyGateway = peyGateway;
        String configuredEmail = environment.get("PAGO_FACIL_DEMO_ADMIN_EMAIL");
        String configuredPassword = environment.get("PAGO_FACIL_DEMO_ADMIN_PASSWORD");
        boolean hasEmail = configuredEmail != null && !configuredEmail.isBlank();
        boolean hasPassword = configuredPassword != null && !configuredPassword.isBlank();
        if (hasEmail != hasPassword) {
            throw new IllegalStateException("Configura PAGO_FACIL_DEMO_ADMIN_EMAIL y "
                    + "PAGO_FACIL_DEMO_ADMIN_PASSWORD juntos para habilitar el acceso demo.");
        }
        if (hasEmail) {
            try {
                configuredEmail = normalizeEmail(configuredEmail);
                validatePassword(configuredPassword);
            } catch (ApiException exception) {
                throw new IllegalStateException("La configuración de la cuenta administradora demo no es válida.");
            }
        } else {
            configuredEmail = null;
        }
        this.demoAdminEmail = configuredEmail;
        try {
            if (hasEmail) {
                provisionDemoAdmin(configuredEmail, configuredPassword);
            } else {
                disableDemoAdmins();
            }
        } catch (SQLException exception) {
            throw new IllegalStateException("No se pudo preparar la cuenta administradora demo.", exception);
        }
    }

    Map<String, Object> register(String businessName, String fullName, String email, String password)
            throws SQLException {
        businessName = requiredText(businessName, "businessName", 120);
        fullName = requiredText(fullName, "fullName", 120);
        email = normalizeEmail(email);
        if (email.equals(demoAdminEmail)) {
            throw new ApiException(409, "EMAIL_ALREADY_REGISTERED", "Ya existe una cuenta con ese correo.");
        }
        validatePassword(password);

        String userId = UUID.randomUUID().toString();
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
        String passwordHash = PasswordHasher.hash(password);
        String token = newToken();
        OffsetDateTime expiresAt = now.plusHours(SESSION_HOURS);

        try (Connection connection = database.getConnection()) {
            connection.setAutoCommit(false);
            try {
                try (PreparedStatement statement = connection.prepareStatement("""
                        INSERT INTO app_users (id, business_name, full_name, email, password_hash, created_at)
                        VALUES (?, ?, ?, ?, ?, ?)
                        """)) {
                    statement.setString(1, userId);
                    statement.setString(2, businessName);
                    statement.setString(3, fullName);
                    statement.setString(4, email);
                    statement.setString(5, passwordHash);
                    statement.setObject(6, now);
                    statement.executeUpdate();
                }
                insertDefaultAccount(connection, userId, businessName, now);
                try (PreparedStatement statement = connection.prepareStatement("""
                        INSERT INTO premium_subscriptions (user_id, plan, status, updated_at)
                        VALUES (?, 'BASIC', 'INACTIVE', ?)
                        """)) {
                    statement.setString(1, userId);
                    statement.setObject(2, now);
                    statement.executeUpdate();
                }
                insertSession(connection, userId, token, expiresAt);
                connection.commit();
            } catch (SQLException exception) {
                connection.rollback();
                if ("23505".equals(exception.getSQLState())) {
                    throw new ApiException(409, "EMAIL_ALREADY_REGISTERED", "Ya existe una cuenta con ese correo.");
                }
                throw exception;
            }
        }
        return sessionResponse(token, expiresAt, userId, businessName, fullName, email, false);
    }

    Map<String, Object> login(String email, String password) throws SQLException {
        email = normalizeEmail(email);
        if (password == null || password.isEmpty() || password.length() > 128) {
            throw invalidCredentials();
        }

        String userId = null;
        String businessName = null;
        String fullName = null;
        String storedEmail = null;
        boolean demoAdmin = false;
        String passwordHash = DUMMY_PASSWORD_HASH;
        try (Connection connection = database.getConnection();
             PreparedStatement statement = connection.prepareStatement("""
                     SELECT id, business_name, full_name, email, password_hash, demo_admin
                     FROM app_users WHERE email = ?
                     """)) {
            statement.setString(1, email);
            try (ResultSet result = statement.executeQuery()) {
                if (result.next()) {
                    userId = result.getString("id");
                    businessName = result.getString("business_name");
                    fullName = result.getString("full_name");
                    storedEmail = result.getString("email");
                    passwordHash = result.getString("password_hash");
                    demoAdmin = result.getBoolean("demo_admin");
                }
            }
        }
        boolean passwordMatches = PasswordHasher.verify(password, passwordHash);
        if (userId == null || !passwordMatches || (demoAdmin && !email.equals(demoAdminEmail))) {
            throw invalidCredentials();
        }

        String token = newToken();
        OffsetDateTime expiresAt = OffsetDateTime.now(ZoneOffset.UTC).plusHours(SESSION_HOURS);
        try (Connection connection = database.getConnection()) {
            cleanExpiredSessions(connection, userId);
            insertSession(connection, userId, token, expiresAt);
        }
        return sessionResponse(token, expiresAt, userId, businessName, fullName, storedEmail, demoAdmin);
    }

    String authenticate(String token) throws SQLException {
        if (token == null || token.isBlank() || token.length() > 256) {
            return null;
        }
        try (Connection connection = database.getConnection();
             PreparedStatement statement = connection.prepareStatement("""
                     SELECT user_id FROM sessions
                     WHERE token_hash = ? AND expires_at > ?
                     """)) {
            statement.setString(1, hashToken(token));
            statement.setObject(2, OffsetDateTime.now(ZoneOffset.UTC));
            try (ResultSet result = statement.executeQuery()) {
                return result.next() ? result.getString("user_id") : null;
            }
        }
    }

    Map<String, Object> user(String userId) throws SQLException {
        try (Connection connection = database.getConnection();
             PreparedStatement statement = connection.prepareStatement("""
                     SELECT id, business_name, full_name, email, demo_admin
                     FROM app_users WHERE id = ?
                     """)) {
            statement.setString(1, userId);
            try (ResultSet result = statement.executeQuery()) {
                if (!result.next()) {
                    throw new ApiException(401, "UNAUTHENTICATED", "La sesión ya no es válida.");
                }
                return userView(result);
            }
        }
    }

    boolean isDemoAdmin(String userId) throws SQLException {
        try (Connection connection = database.getConnection();
             PreparedStatement statement = connection.prepareStatement(
                     "SELECT demo_admin FROM app_users WHERE id = ?")) {
            statement.setString(1, userId);
            try (ResultSet result = statement.executeQuery()) {
                return result.next() && result.getBoolean("demo_admin");
            }
        }
    }

    private void provisionDemoAdmin(String email, String password) throws SQLException {
        try (Connection connection = database.getConnection()) {
            connection.setAutoCommit(false);
            try {
                String existingUserId = null;
                boolean existingIsDemoAdmin = false;
                String existingPasswordHash = null;
                try (PreparedStatement statement = connection.prepareStatement(
                        "SELECT id, demo_admin, password_hash FROM app_users WHERE email = ? FOR UPDATE")) {
                    statement.setString(1, email);
                    try (ResultSet result = statement.executeQuery()) {
                        if (result.next()) {
                            existingUserId = result.getString("id");
                            existingIsDemoAdmin = result.getBoolean("demo_admin");
                            existingPasswordHash = result.getString("password_hash");
                        }
                    }
                }
                if (existingUserId != null && !existingIsDemoAdmin) {
                    throw new IllegalStateException("El correo configurado para la cuenta demo ya pertenece "
                            + "a una cuenta normal. Elige un correo dedicado que no esté registrado.");
                }

                try (PreparedStatement statement = connection.prepareStatement("""
                        DELETE FROM sessions WHERE user_id IN (
                            SELECT id FROM app_users WHERE demo_admin = TRUE AND email <> ?
                        )
                        """)) {
                    statement.setString(1, email);
                    statement.executeUpdate();
                }

                String passwordHash = existingPasswordHash != null
                        && PasswordHasher.verify(password, existingPasswordHash)
                        ? existingPasswordHash : PasswordHasher.hash(password);
                OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
                if (existingUserId == null) {
                    try (PreparedStatement statement = connection.prepareStatement("""
                            INSERT INTO app_users (id, business_name, full_name, email, password_hash, created_at, demo_admin)
                            VALUES (?, 'PAGO FÁCIL Demo', 'Administrador Demo', ?, ?, ?, TRUE)
                            """)) {
                        statement.setString(1, UUID.randomUUID().toString());
                        statement.setString(2, email);
                        statement.setString(3, passwordHash);
                        statement.setObject(4, now);
                        statement.executeUpdate();
                    }
                } else if (!passwordHash.equals(existingPasswordHash)) {
                    try (PreparedStatement statement = connection.prepareStatement(
                            "UPDATE app_users SET password_hash = ? WHERE id = ? AND demo_admin = TRUE")) {
                        statement.setString(1, passwordHash);
                        statement.setString(2, existingUserId);
                        statement.executeUpdate();
                    }
                    try (PreparedStatement statement = connection.prepareStatement(
                            "DELETE FROM sessions WHERE user_id = ?")) {
                        statement.setString(1, existingUserId);
                        statement.executeUpdate();
                    }
                }
                connection.commit();
            } catch (SQLException | RuntimeException exception) {
                connection.rollback();
                throw exception;
            }
        }
    }

    private void disableDemoAdmins() throws SQLException {
        try (Connection connection = database.getConnection();
             PreparedStatement statement = connection.prepareStatement(
                     "DELETE FROM sessions WHERE user_id IN "
                             + "(SELECT id FROM app_users WHERE demo_admin = TRUE)")) {
            statement.executeUpdate();
        }
    }

    void logout(String token) throws SQLException {
        if (token == null || token.isBlank()) {
            return;
        }
        try (Connection connection = database.getConnection();
             PreparedStatement statement = connection.prepareStatement("DELETE FROM sessions WHERE token_hash = ?")) {
            statement.setString(1, hashToken(token));
            statement.executeUpdate();
        }
    }

    void changePassword(String userId, String token, String currentPassword, String newPassword) throws SQLException {
        if (currentPassword == null || currentPassword.isEmpty() || currentPassword.length() > 128) {
            throw currentPasswordInvalid();
        }
        validatePassword(newPassword);
        String currentTokenHash = hashToken(token);
        try (Connection connection = database.getConnection()) {
            connection.setAutoCommit(false);
            try {
                String passwordHash;
                try (PreparedStatement statement = connection.prepareStatement(
                        "SELECT password_hash FROM app_users WHERE id = ? FOR UPDATE")) {
                    statement.setString(1, userId);
                    try (ResultSet result = statement.executeQuery()) {
                        if (!result.next()) {
                            throw new ApiException(401, "UNAUTHENTICATED", "La sesión ya no es válida.");
                        }
                        passwordHash = result.getString("password_hash");
                    }
                }
                if (!PasswordHasher.verify(currentPassword, passwordHash)) {
                    throw currentPasswordInvalid();
                }
                if (PasswordHasher.verify(newPassword, passwordHash)) {
                    throw validation("newPassword", "La nueva contraseña debe ser diferente a la actual.");
                }
                try (PreparedStatement statement = connection.prepareStatement("""
                        SELECT token_hash FROM sessions
                        WHERE token_hash = ? AND user_id = ? AND expires_at > ? FOR UPDATE
                        """)) {
                    statement.setString(1, currentTokenHash);
                    statement.setString(2, userId);
                    statement.setObject(3, OffsetDateTime.now(ZoneOffset.UTC));
                    try (ResultSet result = statement.executeQuery()) {
                        if (!result.next()) {
                            throw new ApiException(401, "UNAUTHENTICATED", "La sesión ya no es válida.");
                        }
                    }
                }
                try (PreparedStatement statement = connection.prepareStatement(
                        "UPDATE app_users SET password_hash = ? WHERE id = ?")) {
                    statement.setString(1, PasswordHasher.hash(newPassword));
                    statement.setString(2, userId);
                    statement.executeUpdate();
                }
                try (PreparedStatement statement = connection.prepareStatement(
                        "DELETE FROM sessions WHERE user_id = ? AND token_hash <> ?")) {
                    statement.setString(1, userId);
                    statement.setString(2, currentTokenHash);
                    statement.executeUpdate();
                }
                connection.commit();
            } catch (SQLException | RuntimeException exception) {
                connection.rollback();
                throw exception;
            }
        }
    }

    Map<String, Object> listAccounts(String userId) throws SQLException {
        List<Map<String, Object>> items = new ArrayList<>();
        try (Connection connection = database.getConnection();
             PreparedStatement statement = connection.prepareStatement("""
                     SELECT id, name, is_default, created_at FROM merchant_accounts
                     WHERE user_id = ? ORDER BY is_default DESC, created_at, id
                     """)) {
            statement.setString(1, userId);
            try (ResultSet result = statement.executeQuery()) {
                while (result.next()) {
                    items.add(accountView(result));
                }
            }
        }
        return Map.of("items", items);
    }

    Map<String, Object> createAccount(String userId, String name) throws SQLException {
        name = requiredText(name, "name", 80);
        String id = UUID.randomUUID().toString();
        OffsetDateTime createdAt = OffsetDateTime.now(ZoneOffset.UTC);
        try (Connection connection = database.getConnection();
             PreparedStatement statement = connection.prepareStatement("""
                     INSERT INTO merchant_accounts (id, user_id, name, is_default, created_at)
                     VALUES (?, ?, ?, FALSE, ?)
                     """)) {
            statement.setString(1, id);
            statement.setString(2, userId);
            statement.setString(3, name);
            statement.setObject(4, createdAt);
            statement.executeUpdate();
        }
        return Map.of("id", id, "name", name, "isDefault", false,
                "createdAt", DateTimeFormatter.ISO_OFFSET_DATE_TIME.format(createdAt));
    }

    void setDefaultAccount(String userId, String accountId) throws SQLException {
        try (Connection connection = database.getConnection()) {
            connection.setAutoCommit(false);
            try {
                try (PreparedStatement lockOwner = connection.prepareStatement(
                        "SELECT id FROM app_users WHERE id = ? FOR UPDATE")) {
                    lockOwner.setString(1, userId);
                    try (ResultSet result = lockOwner.executeQuery()) {
                        if (!result.next()) {
                            throw new ApiException(401, "UNAUTHENTICATED", "La sesión ya no es válida.");
                        }
                    }
                }
                try (PreparedStatement verify = connection.prepareStatement(
                        "SELECT id FROM merchant_accounts WHERE id = ? AND user_id = ? FOR UPDATE")) {
                    verify.setString(1, accountId);
                    verify.setString(2, userId);
                    try (ResultSet result = verify.executeQuery()) {
                        if (!result.next()) {
                            throw notFound();
                        }
                    }
                }
                try (PreparedStatement clear = connection.prepareStatement(
                        "UPDATE merchant_accounts SET is_default = FALSE WHERE user_id = ?")) {
                    clear.setString(1, userId);
                    clear.executeUpdate();
                }
                try (PreparedStatement select = connection.prepareStatement(
                        "UPDATE merchant_accounts SET is_default = TRUE WHERE id = ? AND user_id = ?")) {
                    select.setString(1, accountId);
                    select.setString(2, userId);
                    select.executeUpdate();
                }
                connection.commit();
            } catch (SQLException | RuntimeException exception) {
                connection.rollback();
                throw exception;
            }
        }
    }

    void deleteAccount(String userId, String accountId) throws SQLException {
        try (Connection connection = database.getConnection();
             PreparedStatement statement = connection.prepareStatement("""
                     DELETE FROM merchant_accounts a WHERE a.id = ? AND a.user_id = ? AND a.is_default = FALSE
                     AND NOT EXISTS (SELECT 1 FROM charges c WHERE c.account_id = a.id)
                     """)) {
            statement.setString(1, accountId);
            statement.setString(2, userId);
            if (statement.executeUpdate() == 0) {
                throw new ApiException(409, "ACCOUNT_IN_USE", "No se puede eliminar la cuenta predeterminada o con cobros asociados.");
            }
        }
    }

    Map<String, Object> listCouponCampaigns(String userId) throws SQLException {
        List<Map<String, Object>> items = new ArrayList<>();
        try (Connection connection = database.getConnection();
             PreparedStatement statement = connection.prepareStatement("""
                     SELECT id, title, description, discount_percent, valid_days, terms, active, created_at
                     FROM coupon_campaigns WHERE user_id = ? ORDER BY created_at DESC
                     """)) {
            statement.setString(1, userId);
            try (ResultSet result = statement.executeQuery()) {
                while (result.next()) {
                    items.add(campaignView(result));
                }
            }
        }
        return Map.of("items", items);
    }

    Map<String, Object> createCouponCampaign(String userId, String title, String description,
                                              BigDecimal discountPercent, int validDays, String terms)
            throws SQLException {
        title = requiredText(title, "title", 80);
        description = requiredText(description, "description", 200);
        terms = requiredText(terms, "terms", 500);
        try {
            discountPercent = discountPercent.setScale(2, RoundingMode.UNNECESSARY);
        } catch (ArithmeticException | NullPointerException exception) {
            throw validation("discountPercent", "El descuento debe ser un porcentaje con hasta dos decimales.");
        }
        if (discountPercent.compareTo(BigDecimal.ZERO) <= 0 || discountPercent.compareTo(new BigDecimal("100")) > 0) {
            throw validation("discountPercent", "El descuento debe ser mayor que 0 y no superar el 100%.");
        }
        if (validDays < 1 || validDays > 365) {
            throw validation("validDays", "La vigencia debe ser de 1 a 365 días.");
        }
        String id = UUID.randomUUID().toString();
        OffsetDateTime createdAt = OffsetDateTime.now(ZoneOffset.UTC);
        try (Connection connection = database.getConnection();
             PreparedStatement statement = connection.prepareStatement("""
                     INSERT INTO coupon_campaigns
                     (id, user_id, title, description, discount_percent, valid_days, terms, active, created_at)
                     VALUES (?, ?, ?, ?, ?, ?, ?, TRUE, ?)
                     """)) {
            statement.setString(1, id);
            statement.setString(2, userId);
            statement.setString(3, title);
            statement.setString(4, description);
            statement.setBigDecimal(5, discountPercent);
            statement.setInt(6, validDays);
            statement.setString(7, terms);
            statement.setObject(8, createdAt);
            statement.executeUpdate();
        }
        return Map.of("id", id, "title", title, "description", description, "discountPercent", discountPercent,
                "validDays", validDays, "terms", terms, "active", true,
                "createdAt", DateTimeFormatter.ISO_OFFSET_DATE_TIME.format(createdAt));
    }

    void deactivateCouponCampaign(String userId, String campaignId) throws SQLException {
        try (Connection connection = database.getConnection();
             PreparedStatement statement = connection.prepareStatement("""
                     UPDATE coupon_campaigns SET active = FALSE WHERE id = ? AND user_id = ? AND active = TRUE
                     """)) {
            statement.setString(1, campaignId);
            statement.setString(2, userId);
            if (statement.executeUpdate() == 0) {
                try (PreparedStatement verify = connection.prepareStatement(
                        "SELECT 1 FROM coupon_campaigns WHERE id = ? AND user_id = ?")) {
                    verify.setString(1, campaignId);
                    verify.setString(2, userId);
                    try (ResultSet result = verify.executeQuery()) {
                        if (!result.next()) {
                            throw notFound();
                        }
                    }
                }
            }
        }
    }

    Map<String, Object> publicCoupon(String token) throws SQLException {
        try (Connection connection = database.getConnection();
             PreparedStatement statement = connection.prepareStatement("""
                     SELECT u.business_name, c.title, c.description, c.discount_percent, c.terms,
                            i.expires_at, i.redeemed_at
                     FROM coupon_issues i
                     JOIN coupon_campaigns c ON c.id = i.campaign_id
                     JOIN app_users u ON u.id = i.user_id
                     WHERE i.token = ?
                     """)) {
            statement.setString(1, token);
            try (ResultSet result = statement.executeQuery()) {
                if (!result.next()) {
                    throw notFound();
                }
                OffsetDateTime expiresAt = result.getObject("expires_at", OffsetDateTime.class);
                OffsetDateTime redeemedAt = result.getObject("redeemed_at", OffsetDateTime.class);
                String status = redeemedAt != null ? "REDEEMED"
                        : expiresAt.isAfter(OffsetDateTime.now(ZoneOffset.UTC)) ? "AVAILABLE" : "EXPIRED";
                return Map.of("token", token, "businessName", result.getString("business_name"),
                        "title", result.getString("title"), "description", result.getString("description"),
                        "discountPercent", result.getBigDecimal("discount_percent"),
                        "terms", result.getString("terms"), "expiresAt", DateTimeFormatter.ISO_OFFSET_DATE_TIME.format(expiresAt),
                        "status", status);
            }
        }
    }

    void redeemCoupon(String userId, String token) throws SQLException {
        try (Connection connection = database.getConnection()) {
            connection.setAutoCommit(false);
            try {
                OffsetDateTime expiresAt;
                OffsetDateTime redeemedAt;
                try (PreparedStatement statement = connection.prepareStatement(
                        "SELECT expires_at, redeemed_at FROM coupon_issues WHERE token = ? AND user_id = ? FOR UPDATE")) {
                    statement.setString(1, token);
                    statement.setString(2, userId);
                    try (ResultSet result = statement.executeQuery()) {
                        if (!result.next()) {
                            throw notFound();
                        }
                        expiresAt = result.getObject("expires_at", OffsetDateTime.class);
                        redeemedAt = result.getObject("redeemed_at", OffsetDateTime.class);
                    }
                }
                if (redeemedAt != null) {
                    throw new ApiException(409, "COUPON_ALREADY_REDEEMED", "Este cupón ya fue canjeado.");
                }
                if (!expiresAt.isAfter(OffsetDateTime.now(ZoneOffset.UTC))) {
                    throw new ApiException(409, "COUPON_EXPIRED", "Este cupón ya venció.");
                }
                try (PreparedStatement statement = connection.prepareStatement(
                        "UPDATE coupon_issues SET redeemed_at = ? WHERE token = ?")) {
                    statement.setObject(1, OffsetDateTime.now(ZoneOffset.UTC));
                    statement.setString(2, token);
                    statement.executeUpdate();
                }
                connection.commit();
            } catch (SQLException | RuntimeException exception) {
                connection.rollback();
                throw exception;
            }
        }
    }

    Map<String, Object> premiumStatus(String userId) throws SQLException {
        try (Connection connection = database.getConnection();
             PreparedStatement statement = connection.prepareStatement("""
                     SELECT s.plan, s.status, i.requested_at FROM premium_subscriptions s
                     LEFT JOIN premium_interests i ON i.user_id = s.user_id WHERE s.user_id = ?
                     """)) {
            statement.setString(1, userId);
            try (ResultSet result = statement.executeQuery()) {
                if (!result.next()) {
                    return Map.of("plan", "BASIC", "status", "INACTIVE", "interestRequested", false);
                }
                OffsetDateTime requestedAt = result.getObject("requested_at", OffsetDateTime.class);
                Map<String, Object> view = new LinkedHashMap<>();
                view.put("plan", result.getString("plan"));
                view.put("status", result.getString("status"));
                view.put("interestRequested", requestedAt != null);
                view.put("requestedAt", requestedAt == null ? null : DateTimeFormatter.ISO_OFFSET_DATE_TIME.format(requestedAt));
                return view;
            }
        }
    }

    void requestPremiumInterest(String userId) throws SQLException {
        try (Connection connection = database.getConnection();
             PreparedStatement statement = connection.prepareStatement("""
                     MERGE INTO premium_interests (user_id, requested_at) KEY (user_id) VALUES (?, ?)
                     """)) {
            statement.setString(1, userId);
            statement.setObject(2, OffsetDateTime.now(ZoneOffset.UTC));
            statement.executeUpdate();
        }
    }

    Map<String, Object> assistantMessage(String userId, String message) throws SQLException {
        message = requiredText(message, "message", 500);
        int usedMessages;
        try (Connection connection = database.getConnection()) {
            connection.setAutoCommit(false);
            try {
                try (PreparedStatement statement = connection.prepareStatement(
                        "SELECT id FROM app_users WHERE id = ? FOR UPDATE")) {
                    statement.setString(1, userId);
                    statement.executeQuery().close();
                }
                try (PreparedStatement statement = connection.prepareStatement("""
                        SELECT COUNT(*) FROM assistant_usage
                        WHERE user_id = ? AND created_at >= ?
                        """)) {
                    statement.setString(1, userId);
                    statement.setObject(2, OffsetDateTime.now(ZoneOffset.UTC).minusHours(1));
                    try (ResultSet result = statement.executeQuery()) {
                        result.next();
                        usedMessages = result.getInt(1);
                        if (usedMessages >= 20) {
                            throw new ApiException(429, "ASSISTANT_RATE_LIMIT", "Alcanzaste el límite de 20 mensajes por hora.");
                        }
                    }
                }
                try (PreparedStatement statement = connection.prepareStatement("""
                        SELECT 1 FROM premium_subscriptions WHERE user_id = ? AND plan = 'PREMIUM' AND status = 'ACTIVE'
                        """)) {
                    statement.setString(1, userId);
                    try (ResultSet result = statement.executeQuery()) {
                        if (!result.next()) {
                            throw new ApiException(403, "PREMIUM_REQUIRED", "El asistente requiere un plan Premium activo.");
                        }
                    }
                }
                OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
                try (PreparedStatement statement = connection.prepareStatement(
                        "INSERT INTO assistant_usage (id, user_id, created_at) VALUES (?, ?, ?)")) {
                    statement.setString(1, UUID.randomUUID().toString());
                    statement.setString(2, userId);
                    statement.setObject(3, now);
                    statement.executeUpdate();
                }
                connection.commit();
                return Map.of("reply", assistantReply(message), "stored", false,
                        "remainingThisHour", Math.max(0, 19 - usedMessages));
            } catch (SQLException | RuntimeException exception) {
                connection.rollback();
                throw exception;
            }
        }
    }

    Map<String, Object> createCharge(String userId, String concept, BigDecimal amount, int expirationSeconds,
                                     String accountId, String campaignId) throws SQLException {
        if (amount != null) {
            try {
                amount = amount.setScale(2, RoundingMode.UNNECESSARY);
            } catch (ArithmeticException exception) {
                throw validation("amount", "El monto debe tener como máximo dos decimales.");
            }
            if (amount.compareTo(BigDecimal.ZERO) == 0) {
                amount = null;
            } else if (amount.compareTo(BigDecimal.ZERO) < 0 || amount.compareTo(MAX_AMOUNT) > 0) {
                throw validation("amount", "El monto debe ser cero para monto libre o no superar $999,999.99 MXN.");
            }
        }
        concept = concept == null || concept.isBlank() ? "Cobro" : requiredText(concept, "concept", 40);
        accountId = resolveAccountId(userId, accountId);
        if (campaignId != null) {
            requireActiveCampaign(userId, campaignId);
        }

        String id = UUID.randomUUID().toString();
        String reference = String.format(Locale.ROOT, "%07d", RANDOM.nextInt(9_000_000) + 1_000_000);
        OffsetDateTime createdAt = OffsetDateTime.now(ZoneOffset.UTC);

        // Usar la API key del usuario si el gateway es PeyClient sin clave de entorno
        PeyGateway gateway = this.peyGateway;
        if (gateway instanceof PeyClient pc && pc.isUnconfigured()) {
            String userKey = getUserPeyApiKey(userId);
            if (userKey != null) {
                gateway = PeyClient.withKey(userKey);
            }
        }

        PeyQr peyQr = gateway.createQr(amount, concept, id, expirationSeconds, reference);
        try (Connection connection = database.getConnection();
             PreparedStatement statement = connection.prepareStatement("""
                     INSERT INTO charges (id, user_id, concept, amount, status, created_at, account_id,
                                          coupon_campaign_id, pey_qr_id, qr_string, qr_image, num_ref, expiration_seconds)
                     VALUES (?, ?, ?, ?, 'PENDING', ?, ?, ?, ?, ?, ?, ?, ?)
                     """)) {
            statement.setString(1, id);
            statement.setString(2, userId);
            statement.setString(3, concept);
            if (amount == null) {
                statement.setNull(4, java.sql.Types.DECIMAL);
            } else {
                statement.setBigDecimal(4, amount);
            }
            statement.setObject(5, createdAt);
            statement.setString(6, accountId);
            statement.setString(7, campaignId);
            statement.setString(8, peyQr.id());
            statement.setString(9, peyQr.qrString());
            statement.setString(10, peyQr.qrImage());
            statement.setString(11, reference);
            statement.setInt(12, expirationSeconds);
            statement.executeUpdate();
        }
        return getCharge(userId, id);
    }

    Map<String, Object> listCharges(String userId, int limit, int offset, Map<String, String> filters)
            throws SQLException {
        List<Map<String, Object>> items = new ArrayList<>();
        List<Object> parameters = new ArrayList<>();
        String where = chargeFilter(userId, filters, parameters);
        try (Connection connection = database.getConnection();
             PreparedStatement statement = connection.prepareStatement("""
                     SELECT c.id, c.concept, c.amount, c.status, c.created_at, c.pey_qr_id, c.qr_string, c.qr_image,
                            c.num_ref, c.expiration_seconds, c.account_id, c.coupon_campaign_id,
                            a.name AS account_name
                     FROM charges c LEFT JOIN merchant_accounts a ON a.id = c.account_id
                     """ + where + " ORDER BY c.created_at DESC, c.id DESC LIMIT ? OFFSET ?")) {
            bindParameters(statement, parameters);
            statement.setInt(parameters.size() + 1, limit);
            statement.setInt(parameters.size() + 2, offset);
            try (ResultSet result = statement.executeQuery()) {
                while (result.next()) {
                    items.add(chargeView(connection, result));
                }
            }
        }

        long total;
        try (Connection connection = database.getConnection();
             PreparedStatement statement = connection.prepareStatement("SELECT COUNT(*) FROM charges c" + where)) {
            bindParameters(statement, parameters);
            try (ResultSet result = statement.executeQuery()) {
                result.next();
                total = result.getLong(1);
            }
        }
        return Map.of("items", items, "limit", limit, "offset", offset, "total", total);
    }

    Map<String, Object> dailyReport(String userId, String dateText, String timeZoneText, String accountId)
            throws SQLException {
        if (dateText == null || dateText.isBlank()) {
            throw validation("date", "Indica la fecha del corte.");
        }
        ZoneId zone = parseZone(timeZoneText);
        LocalDate date;
        try {
            date = LocalDate.parse(dateText);
        } catch (DateTimeParseException exception) {
            throw validation("date", "La fecha debe usar el formato AAAA-MM-DD.");
        }
        if (LocalDate.MAX.equals(date)) {
            throw validation("date", "La fecha indicada no puede calcular el siguiente día.");
        }
        OffsetDateTime start = date.atStartOfDay(zone).toInstant().atOffset(ZoneOffset.UTC);
        OffsetDateTime end = date.plusDays(1).atStartOfDay(zone).toInstant().atOffset(ZoneOffset.UTC);
        if (accountId != null && !accountId.isBlank()) {
            requireAccount(userId, accountId);
        }
        String sql = """
                SELECT COUNT(p.transaction_id) AS payment_count, COUNT(DISTINCT c.id) AS charge_count,
                       COALESCE(SUM(p.amount), 0) AS total_received
                FROM charges c JOIN charge_payments p ON p.charge_id = c.id
                WHERE c.user_id = ? AND p.paid_at >= ? AND p.paid_at < ? AND c.status = 'PAID'
                """ + (accountId == null || accountId.isBlank() ? "" : " AND c.account_id = ?");
        try (Connection connection = database.getConnection();
             PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, userId);
            statement.setObject(2, start);
            statement.setObject(3, end);
            if (accountId != null && !accountId.isBlank()) {
                statement.setString(4, accountId);
            }
            try (ResultSet result = statement.executeQuery()) {
                result.next();
                return Map.of("date", date.toString(), "timeZone", zone.getId(),
                        "paymentCount", result.getLong("payment_count"),
                        "chargeCount", result.getLong("charge_count"),
                        "totalReceived", result.getBigDecimal("total_received"));
            }
        }
    }

    Map<String, Object> getCharge(String userId, String chargeId) throws SQLException {
        try (Connection connection = database.getConnection();
             PreparedStatement statement = connection.prepareStatement("""
                     SELECT c.id, c.concept, c.amount, c.status, c.created_at, c.pey_qr_id, c.qr_string, c.qr_image,
                            c.num_ref, c.expiration_seconds, c.account_id, c.coupon_campaign_id,
                            a.name AS account_name
                     FROM charges c LEFT JOIN merchant_accounts a ON a.id = c.account_id
                     WHERE c.id = ? AND c.user_id = ?
                     """)) {
            statement.setString(1, chargeId);
            statement.setString(2, userId);
            try (ResultSet result = statement.executeQuery()) {
                return result.next() ? chargeView(connection, result) : null;
            }
        }
    }

    /**
     * Cancela un cobro PENDING propiedad del usuario.
     * Devuelve true si se canceló, false si no se encontró o no era PENDING.
     */
    boolean cancelCharge(String userId, String chargeId) throws SQLException {
        try (Connection connection = database.getConnection();
             PreparedStatement statement = connection.prepareStatement("""
                     UPDATE charges SET status = 'CANCELLED'
                     WHERE id = ? AND user_id = ? AND status = 'PENDING'
                     """)) {
            statement.setString(1, chargeId);
            statement.setString(2, userId);
            return statement.executeUpdate() > 0;
        }
    }

    // ------------------------------------------------------------------
    // Configuración de integración por usuario (API key de Pey, etc.)
    // ------------------------------------------------------------------

    /** Guarda o actualiza la API key de Pey y el webhook secret del usuario. */
    void saveUserConfig(String userId, String peyApiKey, String peyWebhookSecret) throws SQLException {
        // Validaciones básicas de formato — no revelamos qué valores son correctos
        if (peyApiKey != null && (peyApiKey.isBlank() || peyApiKey.length() > 512)) {
            throw new ApiException(400, "VALIDATION_ERROR", "La API key no tiene un formato válido.");
        }
        if (peyWebhookSecret != null && (peyWebhookSecret.isBlank() || peyWebhookSecret.length() > 512)) {
            throw new ApiException(400, "VALIDATION_ERROR", "El webhook secret no tiene un formato válido.");
        }
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
        try (Connection connection = database.getConnection();
             PreparedStatement statement = connection.prepareStatement("""
                     MERGE INTO user_config (user_id, pey_api_key, pey_webhook_secret, updated_at)
                     KEY (user_id) VALUES (?, ?, ?, ?)
                     """)) {
            statement.setString(1, userId);
            statement.setString(2, peyApiKey);
            statement.setString(3, peyWebhookSecret);
            statement.setObject(4, now);
            statement.executeUpdate();
        }
    }

    /** Devuelve la configuración de integración del usuario (sin exponer valores completos). */
    Map<String, Object> getUserConfig(String userId) throws SQLException {
        try (Connection connection = database.getConnection();
             PreparedStatement statement = connection.prepareStatement("""
                     SELECT pey_api_key, pey_webhook_secret, updated_at FROM user_config WHERE user_id = ?
                     """)) {
            statement.setString(1, userId);
            try (ResultSet result = statement.executeQuery()) {
                if (!result.next()) {
                    return Map.of(
                            "peyApiKeySet", false,
                            "peyWebhookSecretSet", false,
                            "updatedAt", (Object) null
                    );
                }
                String key = result.getString("pey_api_key");
                String secret = result.getString("pey_webhook_secret");
                OffsetDateTime updatedAt = result.getObject("updated_at", OffsetDateTime.class);
                return Map.of(
                        "peyApiKeySet", key != null && !key.isBlank(),
                        "peyApiKeyHint", key != null && key.length() > 8
                                ? key.substring(0, 4) + "..." + key.substring(key.length() - 4)
                                : (key != null && !key.isBlank() ? "****" : ""),
                        "peyWebhookSecretSet", secret != null && !secret.isBlank(),
                        "updatedAt", updatedAt != null
                                ? DateTimeFormatter.ISO_OFFSET_DATE_TIME.format(updatedAt)
                                : null
                );
            }
        }
    }

    /** Devuelve la API key de Pey del usuario para usarla en PeyClient (solo internamente). */
    String getUserPeyApiKey(String userId) throws SQLException {
        try (Connection connection = database.getConnection();
             PreparedStatement statement = connection.prepareStatement("""
                     SELECT pey_api_key FROM user_config WHERE user_id = ?
                     """)) {
            statement.setString(1, userId);
            try (ResultSet result = statement.executeQuery()) {
                if (!result.next()) return null;
                String key = result.getString("pey_api_key");
                return (key != null && !key.isBlank()) ? key : null;
            }
        }
    }

    /** Devuelve el webhook secret de Pey del usuario (solo internamente). */
    String getUserPeyWebhookSecret(String userId) throws SQLException {
        try (Connection connection = database.getConnection();
             PreparedStatement statement = connection.prepareStatement("""
                     SELECT pey_webhook_secret FROM user_config WHERE user_id = ?
                     """)) {
            statement.setString(1, userId);
            try (ResultSet result = statement.executeQuery()) {
                if (!result.next()) return null;
                String secret = result.getString("pey_webhook_secret");
                return (secret != null && !secret.isBlank()) ? secret : null;
            }
        }
    }

    /**
     * Dado el cuerpo crudo de un evento de Pey, busca el cobro por pey_qr_id,
     * obtiene el usuario dueño y devuelve su webhook secret configurado.
     * Devuelve null si no encuentra el cobro o no hay secret configurado.
     */
    String findWebhookSecretForEvent(byte[] rawBody) throws SQLException {
        // Parseo mínimo para extraer codiQrId sin validar la firma aún
        try {
            com.fasterxml.jackson.databind.ObjectMapper om = new com.fasterxml.jackson.databind.ObjectMapper();
            com.fasterxml.jackson.databind.JsonNode event = om.readTree(rawBody);
            com.fasterxml.jackson.databind.JsonNode qrIdNode = event.get("codiQrId");
            if (qrIdNode == null || !qrIdNode.isTextual()) return null;
            String qrId = qrIdNode.textValue();
            if (qrId.isBlank() || qrId.length() > 128) return null;

            try (Connection connection = database.getConnection();
                 PreparedStatement statement = connection.prepareStatement("""
                         SELECT c.user_id FROM charges c WHERE c.pey_qr_id = ?
                         """)) {
                statement.setString(1, qrId);
                try (ResultSet result = statement.executeQuery()) {
                    if (!result.next()) return null;
                    return getUserPeyWebhookSecret(result.getString("user_id"));
                }
            }
        } catch (Exception e) {
            return null;
        }
    }


    boolean processPeyWebhook(String webhookId, JsonNode event) throws SQLException {
        if (!"codi.qr.payment_received".equals(textValue(event, "type"))) {
            return false;
        }
        String qrId = textValue(event, "codiQrId");
        String transactionId = textValue(event, "transactionId");
        JsonNode amountNode = event.get("amount");
        JsonNode paidAtNode = event.get("datePaid");
        if (qrId == null || qrId.isBlank() || qrId.length() > 128
                || transactionId == null || transactionId.isBlank() || transactionId.length() > 64
                || amountNode == null || !amountNode.isNumber()
                || paidAtNode == null || !paidAtNode.canConvertToLong()) {
            throw new ApiException(400, "INVALID_WEBHOOK", "El evento de pago de Pey no tiene los campos requeridos.");
        }

        BigDecimal paidAmount = amountNode.decimalValue();
        try {
            paidAmount = paidAmount.setScale(2, RoundingMode.UNNECESSARY);
        } catch (ArithmeticException exception) {
            throw new ApiException(400, "INVALID_WEBHOOK", "El monto recibido de Pey no es válido.");
        }
        if (paidAmount.compareTo(BigDecimal.ZERO) <= 0) {
            throw new ApiException(400, "INVALID_WEBHOOK", "El monto recibido de Pey no es válido.");
        }
        OffsetDateTime paidAt;
        try {
            paidAt = Instant.ofEpochSecond(paidAtNode.longValue()).atOffset(ZoneOffset.UTC);
        } catch (RuntimeException exception) {
            throw new ApiException(400, "INVALID_WEBHOOK", "La fecha de pago de Pey no es válida.");
        }

        try (Connection connection = database.getConnection()) {
            connection.setAutoCommit(false);
            String chargeId;
            String userId;
            String campaignId;
            String chargeStatus;
            BigDecimal requestedAmount;
            try (PreparedStatement statement = connection.prepareStatement("""
                    SELECT id, user_id, amount, coupon_campaign_id, status
                    FROM charges WHERE pey_qr_id = ? FOR UPDATE
                    """)) {
                statement.setString(1, qrId);
                try (ResultSet result = statement.executeQuery()) {
                    if (!result.next()) {
                        connection.rollback();
                        return false;
                    }
                    chargeId = result.getString("id");
                    userId = result.getString("user_id");
                    requestedAmount = result.getBigDecimal("amount");
                    campaignId = result.getString("coupon_campaign_id");
                    chargeStatus = result.getString("status");
                }
            }

            try (PreparedStatement statement = connection.prepareStatement("""
                    INSERT INTO charge_payments (transaction_id, webhook_id, charge_id, amount, paid_at)
                    VALUES (?, ?, ?, ?, ?)
                    """)) {
                statement.setString(1, transactionId);
                statement.setString(2, webhookId);
                statement.setString(3, chargeId);
                statement.setBigDecimal(4, paidAmount);
                statement.setObject(5, paidAt);
                statement.executeUpdate();
            } catch (SQLException exception) {
                connection.rollback();
                if ("23505".equals(exception.getSQLState())) {
                    return true;
                }
                throw exception;
            }

            boolean amountMatches = requestedAmount == null || requestedAmount.compareTo(paidAmount) == 0;
            if (amountMatches) {
                if (!"PAID".equals(chargeStatus)) {
                    try (PreparedStatement statement = connection.prepareStatement("""
                            UPDATE charges SET status = 'PAID' WHERE id = ? AND status IN ('PENDING', 'EXPIRED')
                            """)) {
                        statement.setString(1, chargeId);
                        if (statement.executeUpdate() > 0) {
                            chargeStatus = "PAID";
                        }
                    }
                }
                if ("PAID".equals(chargeStatus) && campaignId != null) {
                    issueCoupon(connection, userId, campaignId, chargeId, paidAt);
                }
            }
            connection.commit();
            return true;
        }
    }

    private String chargeFilter(String userId, Map<String, String> filters, List<Object> parameters)
            throws SQLException {
        StringBuilder where = new StringBuilder(" WHERE c.user_id = ?");
        parameters.add(userId);
        String status = filters.getOrDefault("status", "").toUpperCase(Locale.ROOT);
        if (!status.isBlank() && !"ALL".equals(status)) {
            if (!List.of("PENDING", "PAID", "EXPIRED", "CANCELLED").contains(status)) {
                throw validation("status", "El estado del cobro no es válido.");
            }
            where.append(" AND (CASE WHEN c.status = 'PENDING' AND c.expiration_seconds > 0 "
                    + "AND DATEADD('SECOND', c.expiration_seconds, c.created_at) <= CURRENT_TIMESTAMP "
                    + "THEN 'EXPIRED' ELSE c.status END) = ?");
            parameters.add(status);
        }
        String accountId = filters.get("accountId");
        if (accountId != null && !accountId.isBlank()) {
            requireAccount(userId, accountId);
            where.append(" AND c.account_id = ?");
            parameters.add(accountId);
        }
        String search = filters.get("search");
        if (search != null && !search.isBlank()) {
            if (search.trim().length() > 80) {
                throw validation("search", "La búsqueda no puede superar 80 caracteres.");
            }
            where.append(" AND (LOWER(c.concept) LIKE ? OR LOWER(c.num_ref) LIKE ? OR LOWER(c.id) LIKE ?)");
            String pattern = "%" + search.trim().toLowerCase(Locale.ROOT) + "%";
            parameters.add(pattern);
            parameters.add(pattern);
            parameters.add(pattern);
        }
        String from = filters.get("from");
        String to = filters.get("to");
        if ((from != null && !from.isBlank()) || (to != null && !to.isBlank())) {
            ZoneId zone = parseZone(filters.get("timeZone"));
            if (from != null && !from.isBlank()) {
                OffsetDateTime start = parseDate(from, "from").atStartOfDay(zone).toInstant().atOffset(ZoneOffset.UTC);
                where.append(" AND c.created_at >= ?");
                parameters.add(start);
            }
            if (to != null && !to.isBlank()) {
                LocalDate inclusiveEnd = parseDate(to, "to");
                if (LocalDate.MAX.equals(inclusiveEnd)) {
                    throw validation("to", "La fecha final no puede calcular el siguiente día.");
                }
                if (from != null && !from.isBlank() && inclusiveEnd.isBefore(parseDate(from, "from"))) {
                    throw validation("to", "La fecha final debe ser igual o posterior a la inicial.");
                }
                OffsetDateTime end = inclusiveEnd.plusDays(1).atStartOfDay(zone).toInstant().atOffset(ZoneOffset.UTC);
                where.append(" AND c.created_at < ?");
                parameters.add(end);
            }
        }
        return where.toString();
    }

    private static void bindParameters(PreparedStatement statement, List<Object> parameters) throws SQLException {
        for (int index = 0; index < parameters.size(); index++) {
            statement.setObject(index + 1, parameters.get(index));
        }
    }

    private static LocalDate parseDate(String value, String field) {
        try {
            return LocalDate.parse(value);
        } catch (DateTimeParseException exception) {
            throw validation(field, "La fecha debe usar el formato AAAA-MM-DD.");
        }
    }

    private static ZoneId parseZone(String value) {
        try {
            return ZoneId.of(value == null || value.isBlank() ? "America/Mexico_City" : value);
        } catch (RuntimeException exception) {
            throw validation("timeZone", "La zona horaria no es válida.");
        }
    }

    private static void insertDefaultAccount(Connection connection, String userId, String name,
                                             OffsetDateTime createdAt) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                INSERT INTO merchant_accounts (id, user_id, name, is_default, created_at)
                VALUES (?, ?, ?, TRUE, ?)
                """)) {
            statement.setString(1, UUID.randomUUID().toString());
            statement.setString(2, userId);
            statement.setString(3, name);
            statement.setObject(4, createdAt);
            statement.executeUpdate();
        }
    }

    private String resolveAccountId(String userId, String requestedId) throws SQLException {
        if (requestedId != null && !requestedId.isBlank()) {
            requireAccount(userId, requestedId);
            return requestedId;
        }
        try (Connection connection = database.getConnection();
             PreparedStatement statement = connection.prepareStatement("""
                     SELECT id FROM merchant_accounts WHERE user_id = ? AND is_default = TRUE
                     """)) {
            statement.setString(1, userId);
            try (ResultSet result = statement.executeQuery()) {
                if (!result.next()) {
                    throw new ApiException(409, "ACCOUNT_NOT_CONFIGURED", "Configura un perfil de cobro antes de crear un QR.");
                }
                return result.getString("id");
            }
        }
    }

    private void requireAccount(String userId, String accountId) throws SQLException {
        try (Connection connection = database.getConnection();
             PreparedStatement statement = connection.prepareStatement(
                     "SELECT 1 FROM merchant_accounts WHERE id = ? AND user_id = ?")) {
            statement.setString(1, accountId);
            statement.setString(2, userId);
            try (ResultSet result = statement.executeQuery()) {
                if (!result.next()) {
                    throw notFound();
                }
            }
        }
    }

    private void requireActiveCampaign(String userId, String campaignId) throws SQLException {
        try (Connection connection = database.getConnection();
             PreparedStatement statement = connection.prepareStatement(
                     "SELECT 1 FROM coupon_campaigns WHERE id = ? AND user_id = ? AND active = TRUE")) {
            statement.setString(1, campaignId);
            statement.setString(2, userId);
            try (ResultSet result = statement.executeQuery()) {
                if (!result.next()) {
                    throw notFound();
                }
            }
        }
    }

    private void issueCoupon(Connection connection, String userId, String campaignId, String chargeId,
                             OffsetDateTime paidAt) throws SQLException {
        try (PreparedStatement existing = connection.prepareStatement(
                "SELECT 1 FROM coupon_issues WHERE charge_id = ?")) {
            existing.setString(1, chargeId);
            try (ResultSet result = existing.executeQuery()) {
                if (result.next()) {
                    return;
                }
            }
        }
        int validDays;
        try (PreparedStatement campaign = connection.prepareStatement("""
                SELECT valid_days FROM coupon_campaigns WHERE id = ? AND user_id = ? AND active = TRUE
                """)) {
            campaign.setString(1, campaignId);
            campaign.setString(2, userId);
            try (ResultSet result = campaign.executeQuery()) {
                if (!result.next()) {
                    return;
                }
                validDays = result.getInt("valid_days");
            }
        }
        try (PreparedStatement insert = connection.prepareStatement("""
                INSERT INTO coupon_issues (token, user_id, campaign_id, charge_id, expires_at)
                VALUES (?, ?, ?, ?, ?)
                """)) {
            insert.setString(1, newToken());
            insert.setString(2, userId);
            insert.setString(3, campaignId);
            insert.setString(4, chargeId);
            insert.setObject(5, paidAt.plusDays(validDays));
            insert.executeUpdate();
        }
    }

    private static Map<String, Object> accountView(ResultSet result) throws SQLException {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("id", result.getString("id"));
        view.put("name", result.getString("name"));
        view.put("isDefault", result.getBoolean("is_default"));
        OffsetDateTime createdAt = result.getObject("created_at", OffsetDateTime.class);
        view.put("createdAt", DateTimeFormatter.ISO_OFFSET_DATE_TIME.format(createdAt));
        return view;
    }

    private static Map<String, Object> campaignView(ResultSet result) throws SQLException {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("id", result.getString("id"));
        view.put("title", result.getString("title"));
        view.put("description", result.getString("description"));
        view.put("discountPercent", result.getBigDecimal("discount_percent"));
        view.put("validDays", result.getInt("valid_days"));
        view.put("terms", result.getString("terms"));
        view.put("active", result.getBoolean("active"));
        view.put("createdAt", DateTimeFormatter.ISO_OFFSET_DATE_TIME.format(
                result.getObject("created_at", OffsetDateTime.class)));
        return view;
    }

    private static String assistantReply(String message) {
        String normalized = message.toLowerCase(Locale.ROOT);
        if (normalized.contains("historial") || normalized.contains("cobro")) {
            return "Consulta Historial para buscar cobros por estado, fecha, perfil o referencia. El estado Pagado depende de la confirmación firmada de Pey.";
        }
        if (normalized.contains("corte") || normalized.contains("día") || normalized.contains("dia")) {
            return "Abre Corte del día, selecciona fecha, zona horaria y perfil. El total suma pagos confirmados dentro de ese día local.";
        }
        if (normalized.contains("qr") || normalized.contains("pago")) {
            return "Puedes crear un QR desde Cobrar. No marques un pago como recibido manualmente; revisa el estado confirmado por el webhook de Pey.";
        }
        if (normalized.contains("cupón") || normalized.contains("cupon")) {
            return "Crea una campaña en Cupones y selecciónala al generar un cobro. El enlace se emite solo cuando Pey confirma el pago.";
        }
        return "Puedo orientar sobre cobros QR, historial, corte diario y cupones. No consulto datos privados ni sustituyo asesoría fiscal o legal.";
    }

    private static Map<String, Object> userView(ResultSet result) throws SQLException {
        return Map.of(
                "id", result.getString("id"),
                "businessName", result.getString("business_name"),
                "fullName", result.getString("full_name"),
                "email", result.getString("email"),
                "isDemoAdmin", result.getBoolean("demo_admin")
        );
    }

    private Map<String, Object> chargeView(Connection connection, ResultSet result) throws SQLException {
        Map<String, Object> view = chargeView(
                result.getString("id"),
                result.getString("concept"),
                result.getBigDecimal("amount"),
                result.getString("status"),
                result.getObject("created_at", OffsetDateTime.class),
                result.getString("pey_qr_id"),
                result.getString("qr_string"),
                result.getString("qr_image"),
                result.getString("num_ref"),
                result.getInt("expiration_seconds")
        );
        String chargeId = result.getString("id");
        view.put("accountId", result.getString("account_id"));
        view.put("accountName", result.getString("account_name"));
        BigDecimal requestedAmount = result.getBigDecimal("amount");
        List<Map<String, Object>> payments = new ArrayList<>();
        BigDecimal totalReceived = BigDecimal.ZERO;
        try (PreparedStatement statement = connection.prepareStatement("""
                SELECT amount, paid_at FROM charge_payments WHERE charge_id = ? ORDER BY paid_at, transaction_id
                """)) {
            statement.setString(1, chargeId);
            try (ResultSet paymentResult = statement.executeQuery()) {
                while (paymentResult.next()) {
                    BigDecimal receivedAmount = paymentResult.getBigDecimal("amount");
                    OffsetDateTime paidAt = paymentResult.getObject("paid_at", OffsetDateTime.class);
                    totalReceived = totalReceived.add(receivedAmount);
                    Map<String, Object> payment = new LinkedHashMap<>();
                    payment.put("number", payments.size() + 1);
                    payment.put("receivedAmount", receivedAmount);
                    payment.put("amountMismatch", requestedAmount != null
                            && requestedAmount.compareTo(receivedAmount) != 0);
                    payment.put("paidAt", DateTimeFormatter.ISO_OFFSET_DATE_TIME.format(paidAt));
                    payments.add(payment);
                }
            }
        }
        view.put("paymentCount", payments.size());
        view.put("totalReceived", totalReceived);
        view.put("payments", payments);
        view.put("couponIssue", couponIssue(connection, chargeId));
        return view;
    }

    private static Map<String, Object> couponIssue(Connection connection, String chargeId) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                SELECT i.token, i.expires_at, i.redeemed_at, c.title, c.discount_percent
                FROM coupon_issues i JOIN coupon_campaigns c ON c.id = i.campaign_id
                WHERE i.charge_id = ?
                """)) {
            statement.setString(1, chargeId);
            try (ResultSet result = statement.executeQuery()) {
                if (!result.next()) {
                    return null;
                }
                String token = result.getString("token");
                OffsetDateTime expiresAt = result.getObject("expires_at", OffsetDateTime.class);
                OffsetDateTime redeemedAt = result.getObject("redeemed_at", OffsetDateTime.class);
                String status = redeemedAt != null ? "REDEEMED"
                        : expiresAt.isAfter(OffsetDateTime.now(ZoneOffset.UTC)) ? "AVAILABLE" : "EXPIRED";
                return Map.of("token", token, "title", result.getString("title"),
                        "discountPercent", result.getBigDecimal("discount_percent"),
                        "expiresAt", DateTimeFormatter.ISO_OFFSET_DATE_TIME.format(expiresAt),
                        "status", status, "publicPath", "/#public-coupon?token=" + token);
            }
        }
    }

    private static Map<String, Object> chargeView(
            String id, String concept, BigDecimal amount, String status, OffsetDateTime createdAt,
            String peyQrId, String qrString, String qrImage, String reference, int expirationSeconds) {
        OffsetDateTime expiresAt = expirationSeconds == 0 ? null : createdAt.plusSeconds(expirationSeconds);
        if ("PENDING".equals(status) && expiresAt != null && !expiresAt.isAfter(OffsetDateTime.now(ZoneOffset.UTC))) {
            status = "EXPIRED";
        }
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("id", id);
        view.put("concept", concept);
        view.put("amount", amount);
        view.put("freeAmount", amount == null);
        view.put("status", status);
        view.put("createdAt", DateTimeFormatter.ISO_OFFSET_DATE_TIME.format(createdAt));
        view.put("expirationSeconds", expirationSeconds);
        view.put("expiresAt", expiresAt == null ? null : DateTimeFormatter.ISO_OFFSET_DATE_TIME.format(expiresAt));
        view.put("reference", reference);
        view.put("peyQrId", peyQrId);
        view.put("qrString", qrString);
        view.put("qrImage", qrImage);
        view.put("paymentCount", 0);
        view.put("totalReceived", BigDecimal.ZERO);
        view.put("payments", List.of());
        return view;
    }

    private static String textValue(JsonNode value, String property) {
        JsonNode field = value.get(property);
        return field != null && field.isTextual() ? field.textValue() : null;
    }

    private static Map<String, Object> sessionResponse(
            String token, OffsetDateTime expiresAt, String id, String businessName, String fullName, String email,
            boolean demoAdmin) {
        return Map.of(
                "accessToken", token,
                "tokenType", "Bearer",
                "expiresAt", DateTimeFormatter.ISO_OFFSET_DATE_TIME.format(expiresAt),
                "user", Map.of("id", id, "businessName", businessName, "fullName", fullName, "email", email,
                        "isDemoAdmin", demoAdmin)
        );
    }

    private static void insertSession(Connection connection, String userId, String token, OffsetDateTime expiresAt)
            throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                INSERT INTO sessions (token_hash, user_id, expires_at) VALUES (?, ?, ?)
                """)) {
            statement.setString(1, hashToken(token));
            statement.setString(2, userId);
            statement.setObject(3, expiresAt);
            statement.executeUpdate();
        }
    }

    private static void cleanExpiredSessions(Connection connection, String userId) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                DELETE FROM sessions WHERE user_id = ? AND expires_at <= ?
                """)) {
            statement.setString(1, userId);
            statement.setObject(2, OffsetDateTime.now(ZoneOffset.UTC));
            statement.executeUpdate();
        }
    }

    private static String normalizeEmail(String email) {
        if (email == null || email.isBlank()) {
            throw validation("email", "El correo electrónico es obligatorio.");
        }
        String normalized = email.trim().toLowerCase(Locale.ROOT);
        if (normalized.length() > 254 || !EMAIL_PATTERN.matcher(normalized).matches()) {
            throw validation("email", "Ingresa un correo electrónico válido.");
        }
        return normalized;
    }

    private static String requiredText(String value, String field, int maximumLength) {
        if (value == null || value.isBlank()) {
            throw validation(field, "Este campo es obligatorio.");
        }
        String normalized = value.trim();
        if (normalized.length() > maximumLength) {
            throw validation(field, "El valor excede la longitud permitida.");
        }
        return normalized;
    }

    private static void validatePassword(String password) {
        if (password == null || password.length() < 8 || password.length() > 128) {
            throw validation("password", "La contraseña debe tener entre 8 y 128 caracteres.");
        }
    }

    private static ApiException invalidCredentials() {
        return new ApiException(401, "INVALID_CREDENTIALS", "Correo o contraseña incorrectos.");
    }

    private static ApiException currentPasswordInvalid() {
        return new ApiException(400, "CURRENT_PASSWORD_INVALID", "La contraseña actual no es correcta.");
    }

    private static ApiException notFound() {
        return new ApiException(404, "NOT_FOUND", "No se encontró el recurso solicitado.");
    }

    private static ApiException validation(String field, String message) {
        return new ApiException(400, "VALIDATION_ERROR", message);
    }

    private static String newToken() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private static String hashToken(String token) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (GeneralSecurityException exception) {
            throw new IllegalStateException("SHA-256 is unavailable", exception);
        }
    }

    private static final class PasswordHasher {
        private static final int ITERATIONS = 210_000;
        private static final int KEY_LENGTH = 256;
        private static final int SALT_LENGTH = 16;

        private static String hash(String password) {
            byte[] salt = new byte[SALT_LENGTH];
            RANDOM.nextBytes(salt);
            byte[] derived = derive(password, salt, ITERATIONS);
            return "pbkdf2_sha256$" + ITERATIONS + "$"
                    + Base64.getEncoder().encodeToString(salt) + "$"
                    + Base64.getEncoder().encodeToString(derived);
        }

        private static boolean verify(String password, String encoded) {
            try {
                String[] parts = encoded.split("\\$", -1);
                if (parts.length != 4 || !"pbkdf2_sha256".equals(parts[0])) {
                    return false;
                }
                int iterations = Integer.parseInt(parts[1]);
                if (iterations < 100_000 || iterations > 1_000_000) {
                    return false;
                }
                byte[] salt = Base64.getDecoder().decode(parts[2]);
                byte[] expected = Base64.getDecoder().decode(parts[3]);
                return MessageDigest.isEqual(expected, derive(password, salt, iterations));
            } catch (IllegalArgumentException exception) {
                return false;
            }
        }

        private static byte[] derive(String password, byte[] salt, int iterations) {
            PBEKeySpec specification = new PBEKeySpec(password.toCharArray(), salt, iterations, KEY_LENGTH);
            try {
                return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
                        .generateSecret(specification).getEncoded();
            } catch (GeneralSecurityException exception) {
                throw new IllegalStateException("PBKDF2 is unavailable", exception);
            } finally {
                specification.clearPassword();
            }
        }
    }
}