package org.example;

import java.io.IOException;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

public final class Database {
    private final String jdbcUrl;
    private final String username;
    private final String password;

    public Database(String jdbcUrl) throws SQLException {
        this(jdbcUrl, "sa", "");
    }

    private Database(String jdbcUrl, String username, String password) throws SQLException {
        this.jdbcUrl = jdbcUrl;
        this.username = username;
        this.password = password;
        initialize();
    }

    public static Database fromEnvironment() throws IOException, SQLException {
        Settings settings = settingsFrom(System.getenv());
        if (!settings.postgres()) {
            Files.createDirectories(settings.databasePath().getParent());
        }
        return new Database(settings.jdbcUrl(), settings.username(), settings.password());
    }

    static Settings settingsFrom(Map<String, String> environment) {
        String databaseUrl = environment.get("PAGO_FACIL_DATABASE_URL");
        String username = environment.get("PAGO_FACIL_DATABASE_USER");
        String password = environment.get("PAGO_FACIL_DATABASE_PASSWORD");
        if (databaseUrl != null || username != null || password != null) {
            if (databaseUrl == null || databaseUrl.isBlank() || username == null || username.isBlank()
                    || password == null || password.isBlank()) {
                throw new IllegalStateException("Configura PAGO_FACIL_DATABASE_URL, "
                        + "PAGO_FACIL_DATABASE_USER y PAGO_FACIL_DATABASE_PASSWORD para PostgreSQL.");
            }
            return new Settings(requireEncryptedPostgresUrl(databaseUrl.trim()), username.trim(), password,
                    true, null);
        }
        if ("production".equalsIgnoreCase(environment.getOrDefault("PAGO_FACIL_ENV", "").trim())) {
            throw new IllegalStateException("PAGO_FACIL_ENV=production requiere configurar la conexión PostgreSQL.");
        }

        String configuredPath = environment.getOrDefault("PAGO_FACIL_DB_PATH", "data/pagofacil");
        Path databasePath = Path.of(configuredPath).toAbsolutePath().normalize();
        String jdbcUrl = "jdbc:h2:file:" + databasePath.toString().replace('\\', '/')
                + ";DB_CLOSE_ON_EXIT=FALSE";
        return new Settings(jdbcUrl, "sa", "", false, databasePath);
    }

    private static String requireEncryptedPostgresUrl(String jdbcUrl) {
        if (!jdbcUrl.startsWith("jdbc:postgresql://")) {
            throw new IllegalStateException("PAGO_FACIL_DATABASE_URL debe ser un URL JDBC de PostgreSQL.");
        }
        URI uri;
        try {
            uri = URI.create(jdbcUrl.substring("jdbc:".length()));
        } catch (IllegalArgumentException exception) {
            throw new IllegalStateException("PAGO_FACIL_DATABASE_URL no es válido.");
        }
        if (uri.getHost() == null || uri.getRawUserInfo() != null || uri.getPath() == null
                || uri.getPath().length() < 2 || uri.getFragment() != null) {
            throw new IllegalStateException("PAGO_FACIL_DATABASE_URL debe incluir host y base de datos, "
                    + "sin credenciales embebidas.");
        }

        Map<String, String> queryParameters = new HashMap<>();
        String rawQuery = uri.getRawQuery();
        if (rawQuery != null && !rawQuery.isBlank()) {
            try {
                for (String part : rawQuery.split("&")) {
                    String[] pair = part.split("=", 2);
                    String decodedKey = URLDecoder.decode(pair[0], StandardCharsets.UTF_8);
                    String key = decodedKey.toLowerCase(Locale.ROOT);
                    String value = pair.length == 2
                            ? URLDecoder.decode(pair[1], StandardCharsets.UTF_8) : "";
                    if (("sslmode".equals(key) && !"sslmode".equals(decodedKey))
                            || "user".equals(key) || "password".equals(key)
                            || queryParameters.putIfAbsent(key, value) != null) {
                        throw new IllegalStateException("El URL JDBC no debe incluir credenciales "
                                + "ni parámetros duplicados.");
                    }
                }
            } catch (IllegalArgumentException exception) {
                throw new IllegalStateException("Los parámetros de PAGO_FACIL_DATABASE_URL no son válidos.");
            }
        }

        String sslMode = queryParameters.get("sslmode");
        if (sslMode == null) {
            return jdbcUrl + (rawQuery == null || rawQuery.isBlank() ? "?" : "&") + "sslmode=require";
        }
        if (!"require".equalsIgnoreCase(sslMode) && !"verify-ca".equalsIgnoreCase(sslMode)
                && !"verify-full".equalsIgnoreCase(sslMode)) {
            throw new IllegalStateException("La conexión PostgreSQL debe usar sslmode=require, "
                    + "verify-ca o verify-full.");
        }
        return jdbcUrl;
    }

    Connection getConnection() throws SQLException {
        return DriverManager.getConnection(jdbcUrl, username, password);
    }

    private void initialize() throws SQLException {
        try (Connection connection = getConnection(); Statement statement = connection.createStatement()) {
            statement.execute("""
                    CREATE TABLE IF NOT EXISTS app_users (
                        id VARCHAR(36) PRIMARY KEY,
                        business_name VARCHAR(120) NOT NULL,
                        full_name VARCHAR(120) NOT NULL,
                        email VARCHAR(254) NOT NULL UNIQUE,
                        password_hash VARCHAR(512) NOT NULL,
                        created_at TIMESTAMP WITH TIME ZONE NOT NULL,
                        demo_admin BOOLEAN NOT NULL DEFAULT FALSE
                    )
                    """);
            statement.execute("ALTER TABLE app_users ADD COLUMN IF NOT EXISTS demo_admin BOOLEAN NOT NULL DEFAULT FALSE");
            statement.execute("""
                    CREATE TABLE IF NOT EXISTS sessions (
                        token_hash CHAR(64) PRIMARY KEY,
                        user_id VARCHAR(36) NOT NULL,
                        expires_at TIMESTAMP WITH TIME ZONE NOT NULL,
                        FOREIGN KEY (user_id) REFERENCES app_users(id) ON DELETE CASCADE
                    )
                    """);
            statement.execute("CREATE INDEX IF NOT EXISTS sessions_user_idx ON sessions(user_id)");
            statement.execute("""
                    CREATE TABLE IF NOT EXISTS charges (
                        id VARCHAR(36) PRIMARY KEY,
                        user_id VARCHAR(36) NOT NULL,
                        concept VARCHAR(80) NOT NULL,
                        amount DECIMAL(12, 2) CHECK (amount > 0),
                        status VARCHAR(16) NOT NULL CHECK (status IN ('PENDING', 'PAID', 'EXPIRED', 'CANCELLED')),
                        created_at TIMESTAMP WITH TIME ZONE NOT NULL,
                        FOREIGN KEY (user_id) REFERENCES app_users(id) ON DELETE CASCADE
                    )
                    """);
            statement.execute("CREATE INDEX IF NOT EXISTS charges_owner_created_idx ON charges(user_id, created_at)");
            statement.execute("CREATE TABLE IF NOT EXISTS merchant_accounts ("
                    + "id VARCHAR(36) PRIMARY KEY, user_id VARCHAR(36) NOT NULL, name VARCHAR(120) NOT NULL, "
                    + "is_default BOOLEAN NOT NULL DEFAULT FALSE, created_at TIMESTAMP WITH TIME ZONE NOT NULL, "
                    + "FOREIGN KEY (user_id) REFERENCES app_users(id) ON DELETE CASCADE)");
            statement.execute(isPostgres()
                    ? "ALTER TABLE merchant_accounts ALTER COLUMN name TYPE VARCHAR(120)"
                    : "ALTER TABLE merchant_accounts ALTER COLUMN name VARCHAR(120)");
            statement.execute("CREATE INDEX IF NOT EXISTS merchant_accounts_owner_idx ON merchant_accounts(user_id)");
            statement.execute("ALTER TABLE charges ADD COLUMN IF NOT EXISTS account_id VARCHAR(36)");
            statement.execute("CREATE TABLE IF NOT EXISTS coupon_campaigns ("
                    + "id VARCHAR(36) PRIMARY KEY, user_id VARCHAR(36) NOT NULL, title VARCHAR(80) NOT NULL, "
                    + "description VARCHAR(200) NOT NULL, discount_percent DECIMAL(5, 2) NOT NULL "
                    + "CHECK (discount_percent > 0 AND discount_percent <= 100), valid_days INT NOT NULL "
                    + "CHECK (valid_days BETWEEN 1 AND 365), terms VARCHAR(500) NOT NULL, active BOOLEAN NOT NULL, "
                    + "created_at TIMESTAMP WITH TIME ZONE NOT NULL, "
                    + "FOREIGN KEY (user_id) REFERENCES app_users(id) ON DELETE CASCADE)");
            statement.execute("CREATE INDEX IF NOT EXISTS coupon_campaigns_owner_idx ON coupon_campaigns(user_id)");
            statement.execute("ALTER TABLE charges ADD COLUMN IF NOT EXISTS coupon_campaign_id VARCHAR(36)");
            statement.execute("ALTER TABLE charges ADD COLUMN IF NOT EXISTS pey_qr_id VARCHAR(128)");
            statement.execute("ALTER TABLE charges ADD COLUMN IF NOT EXISTS qr_string TEXT");
            statement.execute("ALTER TABLE charges ADD COLUMN IF NOT EXISTS qr_image TEXT");
            statement.execute("ALTER TABLE charges ALTER COLUMN amount DROP NOT NULL");
            statement.execute("ALTER TABLE charges ADD COLUMN IF NOT EXISTS num_ref VARCHAR(7)");
            statement.execute("ALTER TABLE charges ADD COLUMN IF NOT EXISTS expiration_seconds INT DEFAULT 600 NOT NULL");
            statement.execute("CREATE UNIQUE INDEX IF NOT EXISTS charges_pey_qr_idx ON charges(pey_qr_id)");
            statement.execute("CREATE TABLE IF NOT EXISTS coupon_issues ("
                    + "token VARCHAR(64) PRIMARY KEY, user_id VARCHAR(36) NOT NULL, campaign_id VARCHAR(36) NOT NULL, "
                    + "charge_id VARCHAR(36) NOT NULL UNIQUE, expires_at TIMESTAMP WITH TIME ZONE NOT NULL, "
                    + "redeemed_at TIMESTAMP WITH TIME ZONE, "
                    + "FOREIGN KEY (user_id) REFERENCES app_users(id) ON DELETE CASCADE, "
                    + "FOREIGN KEY (campaign_id) REFERENCES coupon_campaigns(id), "
                    + "FOREIGN KEY (charge_id) REFERENCES charges(id) ON DELETE CASCADE)");
            statement.execute("CREATE TABLE IF NOT EXISTS premium_subscriptions ("
                    + "user_id VARCHAR(36) PRIMARY KEY, plan VARCHAR(16) NOT NULL DEFAULT 'BASIC', "
                    + "status VARCHAR(16) NOT NULL DEFAULT 'INACTIVE', updated_at TIMESTAMP WITH TIME ZONE NOT NULL, "
                    + "FOREIGN KEY (user_id) REFERENCES app_users(id) ON DELETE CASCADE)");
            statement.execute("CREATE TABLE IF NOT EXISTS premium_interests ("
                    + "user_id VARCHAR(36) PRIMARY KEY, requested_at TIMESTAMP WITH TIME ZONE NOT NULL, "
                    + "FOREIGN KEY (user_id) REFERENCES app_users(id) ON DELETE CASCADE)");
            statement.execute("CREATE TABLE IF NOT EXISTS assistant_usage ("
                    + "id VARCHAR(36) PRIMARY KEY, user_id VARCHAR(36) NOT NULL, "
                    + "created_at TIMESTAMP WITH TIME ZONE NOT NULL, "
                    + "FOREIGN KEY (user_id) REFERENCES app_users(id) ON DELETE CASCADE)");
            statement.execute("CREATE INDEX IF NOT EXISTS assistant_usage_owner_time_idx "
                    + "ON assistant_usage(user_id, created_at)");
            statement.execute("""
                    CREATE TABLE IF NOT EXISTS charge_payments (
                        transaction_id VARCHAR(64) PRIMARY KEY,
                        webhook_id VARCHAR(256) NOT NULL UNIQUE,
                        charge_id VARCHAR(36) NOT NULL,
                        amount DECIMAL(12, 2) NOT NULL CHECK (amount > 0),
                        paid_at TIMESTAMP WITH TIME ZONE NOT NULL,
                        FOREIGN KEY (charge_id) REFERENCES charges(id) ON DELETE CASCADE
                    )
                    """);
            statement.execute("""
                    CREATE TABLE IF NOT EXISTS user_config (
                        user_id VARCHAR(36) PRIMARY KEY,
                        pey_api_key VARCHAR(512),
                        pey_webhook_secret VARCHAR(512),
                        updated_at TIMESTAMP WITH TIME ZONE NOT NULL,
                        FOREIGN KEY (user_id) REFERENCES app_users(id) ON DELETE CASCADE
                    )
                    """);
            ensureDefaultAccounts(connection);
            statement.execute("UPDATE charges SET account_id = (SELECT id FROM merchant_accounts a "
                    + "WHERE a.user_id = charges.user_id AND a.is_default = TRUE) WHERE account_id IS NULL");
            statement.execute("INSERT INTO premium_subscriptions (user_id, plan, status, updated_at) "
                    + "SELECT u.id, 'BASIC', 'INACTIVE', u.created_at FROM app_users u "
                    + "WHERE NOT EXISTS (SELECT 1 FROM premium_subscriptions p WHERE p.user_id = u.id)");
        }
    }

    private static void ensureDefaultAccounts(Connection connection) throws SQLException {
        try (var users = connection.createStatement().executeQuery("SELECT id, business_name FROM app_users")) {
            while (users.next()) {
                String userId = users.getString("id");
                try (var check = connection.prepareStatement(
                        "SELECT 1 FROM merchant_accounts WHERE user_id = ? AND is_default = TRUE")) {
                    check.setString(1, userId);
                    try (var existing = check.executeQuery()) {
                        if (existing.next()) {
                            continue;
                        }
                    }
                }
                try (var insert = connection.prepareStatement("""
                        INSERT INTO merchant_accounts (id, user_id, name, is_default, created_at)
                        VALUES (?, ?, ?, TRUE, ?)
                        """)) {
                    insert.setString(1, UUID.randomUUID().toString());
                    insert.setString(2, userId);
                    insert.setString(3, users.getString("business_name"));
                    insert.setObject(4, OffsetDateTime.now(ZoneOffset.UTC));
                    insert.executeUpdate();
                }
            }
        }
    }

    private boolean isPostgres() {
        return jdbcUrl.startsWith("jdbc:postgresql:");
    }

    record Settings(String jdbcUrl, String username, String password, boolean postgres, Path databasePath) {
    }
}