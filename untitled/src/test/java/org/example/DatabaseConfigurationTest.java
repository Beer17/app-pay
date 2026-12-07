package org.example;

import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DatabaseConfigurationTest {
    @Test
    void postgresConfigurationAddsTlsAndKeepsCredentialsSeparate() {
        Database.Settings settings = Database.settingsFrom(Map.of(
                "PAGO_FACIL_DATABASE_URL", "jdbc:postgresql://db.example.test:5432/postgres",
                "PAGO_FACIL_DATABASE_USER", "postgres",
                "PAGO_FACIL_DATABASE_PASSWORD", "local-secret"
        ));

        assertTrue(settings.postgres());
        assertEquals("jdbc:postgresql://db.example.test:5432/postgres?sslmode=require", settings.jdbcUrl());
        assertEquals("postgres", settings.username());
        assertEquals("local-secret", settings.password());
    }

    @Test
    void postgresConfigurationPreservesSecureSslSettingsAndExistingQuery() {
        Database.Settings settings = Database.settingsFrom(Map.of(
                "PAGO_FACIL_DATABASE_URL",
                "jdbc:postgresql://db.example.test:5432/postgres?ApplicationName=PagoFacil&sslmode=verify-full",
                "PAGO_FACIL_DATABASE_USER", "postgres",
                "PAGO_FACIL_DATABASE_PASSWORD", "local-secret"
        ));

        assertEquals("jdbc:postgresql://db.example.test:5432/postgres?ApplicationName=PagoFacil&sslmode=verify-full",
                settings.jdbcUrl());
    }

    @Test
    void postgresConfigurationRejectsMissingSecretsAndUnencryptedConnections() {
        assertThrows(IllegalStateException.class, () -> Database.settingsFrom(Map.of(
                "PAGO_FACIL_DATABASE_URL", "jdbc:postgresql://db.example.test:5432/postgres"
        )));
        assertThrows(IllegalStateException.class, () -> Database.settingsFrom(Map.of(
                "PAGO_FACIL_DATABASE_URL", "jdbc:postgresql://db.example.test:5432/postgres?sslmode=disable",
                "PAGO_FACIL_DATABASE_USER", "postgres",
                "PAGO_FACIL_DATABASE_PASSWORD", "local-secret"
        )));
        assertThrows(IllegalStateException.class, () -> Database.settingsFrom(Map.of(
                "PAGO_FACIL_DATABASE_URL", "jdbc:postgresql://db.example.test:5432/postgres?SSLMODE=require",
                "PAGO_FACIL_DATABASE_USER", "postgres",
                "PAGO_FACIL_DATABASE_PASSWORD", "local-secret"
        )));
    }

    @Test
    void postgresConfigurationRejectsEmbeddedCredentialsAndInvalidProductionFallback() {
        assertThrows(IllegalStateException.class, () -> Database.settingsFrom(Map.of(
                "PAGO_FACIL_DATABASE_URL", "jdbc:postgresql://db.example.test:5432/postgres?password=secret",
                "PAGO_FACIL_DATABASE_USER", "postgres",
                "PAGO_FACIL_DATABASE_PASSWORD", "local-secret"
        )));
        assertThrows(IllegalStateException.class, () -> Database.settingsFrom(Map.of(
                "PAGO_FACIL_ENV", "production"
        )));
    }

    @Test
    void h2RemainsTheDefaultOutsideProduction() {
        Database.Settings settings = Database.settingsFrom(Map.of("PAGO_FACIL_DB_PATH", "data/test-db"));

        assertFalse(settings.postgres());
        assertTrue(settings.jdbcUrl().startsWith("jdbc:h2:file:"));
        assertEquals("sa", settings.username());
    }
}