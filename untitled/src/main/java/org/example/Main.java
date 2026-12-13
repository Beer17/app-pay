package org.example;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

public class Main {
    public static void main(String[] args) throws IOException, java.sql.SQLException {
        int port = Integer.parseInt(System.getenv().getOrDefault("PAGO_FACIL_PORT", "8080"));
        String host = System.getenv().getOrDefault("PAGO_FACIL_HOST", "127.0.0.1");
        HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getByName(host), port), 0);
        Database database = Database.fromEnvironment();
        new ApiServer(database).register(server);

        server.createContext("/", exchange -> {
            String path = exchange.getRequestURI().getPath();
            if ("GET".equals(exchange.getRequestMethod()) || "HEAD".equals(exchange.getRequestMethod())) {
                serveResource(exchange, path);
            } else {
                exchange.sendResponseHeaders(405, -1);
            }
        });

        server.setExecutor(null);
        server.start();
        System.out.println("PAGO FÁCIL disponible en http://" + host + ":" + server.getAddress().getPort());

        Runtime.getRuntime().addShutdownHook(new Thread(() -> server.stop(0)));
    }

    private static void serveResource(HttpExchange exchange, String path) throws IOException {
        if ("/app.apk".equals(path)) {
            serveApk(exchange);
            return;
        }

        String resourcePath = "/".equals(path) ? "/index.html" : path;
        if (resourcePath.startsWith("/")) {
            resourcePath = resourcePath.substring(1);
        }

        try (var stream = Main.class.getClassLoader().getResourceAsStream(resourcePath)) {
            if (stream == null) {
                sendText(exchange, 404, "Recurso no encontrado");
                return;
            }

            byte[] body = stream.readAllBytes();
            exchange.getResponseHeaders().set("Content-Type", contentType(resourcePath));
            exchange.getResponseHeaders().set("Cache-Control", "no-cache");
            exchange.getResponseHeaders().set("X-Content-Type-Options", "nosniff");
            exchange.sendResponseHeaders(200, "HEAD".equals(exchange.getRequestMethod()) ? -1 : body.length);
            if (!"HEAD".equals(exchange.getRequestMethod())) {
                try (var output = exchange.getResponseBody()) {
                    output.write(body);
                }
            }
        }
    }

    private static void serveApk(HttpExchange exchange) throws IOException {
        Path apk = Path.of("android", "app", "build", "outputs", "apk", "debug", "app-debug.apk")
                .toAbsolutePath()
                .normalize();
        if (!Files.isRegularFile(apk)) {
            sendText(exchange, 404, "El APK aún no está generado. Ejecuta .\\gradlew.bat -p android assembleDebug.");
            return;
        }

        exchange.getResponseHeaders().set("Content-Type", "application/vnd.android.package-archive");
        exchange.getResponseHeaders().set("Content-Disposition", "attachment; filename=\"pago-facil.apk\"");
        exchange.getResponseHeaders().set("X-Content-Type-Options", "nosniff");
        exchange.sendResponseHeaders(200, "HEAD".equals(exchange.getRequestMethod()) ? -1 : Files.size(apk));
        if (!"HEAD".equals(exchange.getRequestMethod())) {
            try (var input = Files.newInputStream(apk, StandardOpenOption.READ);
                 var output = exchange.getResponseBody()) {
                input.transferTo(output);
            }
        }
    }

    private static void sendText(HttpExchange exchange, int status, String text) throws IOException {
        byte[] body = text.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "text/plain; charset=utf-8");
        exchange.sendResponseHeaders(status, body.length);
        try (var output = exchange.getResponseBody()) {
            output.write(body);
        }
    }

    private static String contentType(String path) {
        if (path.endsWith(".css")) {
            return "text/css; charset=utf-8";
        }
        if (path.endsWith(".js")) {
            return "application/javascript; charset=utf-8";
        }
        if (path.endsWith(".html")) {
            return "text/html; charset=utf-8";
        }
        if (path.endsWith(".webmanifest")) {
            return "application/manifest+json; charset=utf-8";
        }
        if (path.endsWith(".svg")) {
            return "image/svg+xml; charset=utf-8";
        }
        if (path.endsWith(".ttf")) {
            return "font/ttf";
        }
        if (path.endsWith(".txt")) {
            return "text/plain; charset=utf-8";
        }
        if (path.endsWith(".apk")) {
            return "application/vnd.android.package-archive";
        }
        return "application/octet-stream";
    }
}
