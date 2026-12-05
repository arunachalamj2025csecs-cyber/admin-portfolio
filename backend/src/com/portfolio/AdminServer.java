package com.portfolio;

import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;

public class AdminServer {
    private static final int PORT = Integer.parseInt(System.getenv().getOrDefault("PORT", "8081"));
    private static final String OWNER_EMAIL = "arunachalam.j.2025.csecs@rajalakshmi.edu.in";
    private static final String DEFAULT_GOOGLE_CLIENT_ID = "682256783245-329sju1uoqes62looa5j525gbt3j4b71.apps.googleusercontent.com";
    private static final String ENV_GOOGLE_CLIENT_ID = System.getenv().getOrDefault("GOOGLE_CLIENT_ID", DEFAULT_GOOGLE_CLIENT_ID).trim();
    private static final Path WEB_ROOT = Paths.get(".").toAbsolutePath().normalize();
    private static final Path SHARED_STATE_FILE = WEB_ROOT.getParent().resolve("shared-portfolio-state.json");
    private static final Path SHARED_MESSAGES_FILE = WEB_ROOT.getParent().resolve("shared-contact-messages.json");
    private static final Path TOKEN_FILE = WEB_ROOT.resolve("backend/.admin-tokens");
    private static final Set<String> VALID_TOKENS = ConcurrentHashMap.newKeySet();
    private static final HttpClient HTTP = HttpClient.newHttpClient();

    static {
        try {
            if (Files.exists(TOKEN_FILE)) {
                VALID_TOKENS.addAll(Files.readAllLines(TOKEN_FILE, StandardCharsets.UTF_8));
            }
        } catch (IOException ignored) {
        }
    }

    private static void persistToken(String token) {
        VALID_TOKENS.add(token);
        try {
            Files.createDirectories(TOKEN_FILE.getParent());
            Files.write(TOKEN_FILE, VALID_TOKENS, StandardCharsets.UTF_8);
        } catch (IOException ignored) {
        }
    }

    public static void main(String[] args) throws Exception {
        System.out.println("Initializing MySQL schema for Admin Portal...");
        try {
            Db.ensureSchema();
            System.out.println("MySQL connected and schema verified.");
        } catch (SQLException e) {
            System.err.println("WARNING: Could not connect to MySQL on startup: " + e.getMessage());
            System.err.println("Set DB_USER / DB_PASS env vars if MySQL requires credentials.");
        }

        HttpServer server = HttpServer.create(new InetSocketAddress(PORT), 0);
        server.createContext("/api/", AdminServer::handleApi);
        server.createContext("/", AdminServer::handleStatic);
        server.setExecutor(Executors.newFixedThreadPool(8));
        server.start();

        System.out.println("Admin Portal Backend running at http://localhost:" + PORT + "/");
    }

    private static void handleApi(HttpExchange ex) throws IOException {
        addCors(ex.getResponseHeaders());
        if ("OPTIONS".equalsIgnoreCase(ex.getRequestMethod())) {
            ex.sendResponseHeaders(204, -1);
            return;
        }

        String path = ex.getRequestURI().getPath();
        String method = ex.getRequestMethod().toUpperCase();

        try {
            if ("GET".equals(method) && "/api/health".equals(path)) {
                try (Connection ignored = Db.getConnection()) {
                    sendJson(ex, 200, "{\"ok\":true,\"service\":\"admin-portal\",\"db\":\"mysql\"}");
                }
                return;
            }

            if ("GET".equals(method) && "/api/auth/public-config".equals(path)) {
                handleGetPublicAuthConfig(ex);
                return;
            }

            if ("POST".equals(method) && "/api/auth/login".equals(path)) {
                sendJson(ex, 403, "{\"error\":\"Password login is disabled. Use Sign in with Google.\"}");
                return;
            }

            if ("POST".equals(method) && "/api/auth/google".equals(path)) {
                handleGoogleLogin(ex);
                return;
            }

            if ("GET".equals(method) && "/api/auth/settings".equals(path)) {
                if (!requireAuth(ex)) return;
                handleGetAuthSettings(ex);
                return;
            }

            if ("PUT".equals(method) && "/api/auth/credentials".equals(path)) {
                if (!requireAuth(ex)) return;
                handleUpdateCredentials(ex);
                return;
            }

            if ("PUT".equals(method) && "/api/auth/google-settings".equals(path)) {
                if (!requireAuth(ex)) return;
                handleUpdateGoogleSettings(ex);
                return;
            }

            if ("GET".equals(method) && "/api/portfolio".equals(path)) {
                if (!requireAuth(ex)) return;
                handleGetPortfolio(ex);
                return;
            }

            if ("PUT".equals(method) && "/api/portfolio".equals(path)) {
                if (!requireAuth(ex)) return;
                handleSavePortfolio(ex);
                return;
            }

            if ("POST".equals(method) && "/api/portfolio/reset".equals(path)) {
                if (!requireAuth(ex)) return;
                handleResetPortfolio(ex);
                return;
            }

            if ("GET".equals(method) && "/api/messages".equals(path)) {
                if (!requireAuth(ex)) return;
                handleGetMessages(ex);
                return;
            }

            if (path.startsWith("/api/messages/")) {
                if (!requireAuth(ex)) return;
                String msgId = path.substring("/api/messages/".length());
                if ("PATCH".equals(method)) {
                    handleMarkMessageRead(ex, msgId);
                    return;
                }
                if ("DELETE".equals(method)) {
                    handleDeleteMessage(ex, msgId);
                    return;
                }
            }

            sendJson(ex, 404, "{\"error\":\"Not found\"}");
        } catch (SQLException e) {
            sendJson(ex, 500, "{\"error\":" + JsonUtil.quote("Database error: " + e.getMessage()) + "}");
        } catch (Exception e) {
            sendJson(ex, 500, "{\"error\":" + JsonUtil.quote("Server error: " + e.getMessage()) + "}");
        }
    }

    private static void handleGetPublicAuthConfig(HttpExchange ex) throws IOException, SQLException {
        String clientId = ENV_GOOGLE_CLIENT_ID;
        try (Connection conn = Db.getConnection();
             PreparedStatement ps = conn.prepareStatement("SELECT google_client_id FROM admin_users WHERE id = 1");
             ResultSet rs = ps.executeQuery()) {
            if (rs.next()) {
                String dbClientId = rs.getString("google_client_id");
                if (dbClientId != null && !dbClientId.isBlank()) {
                    clientId = dbClientId.trim();
                }
            }
        } catch (SQLException ignored) {
        }
        sendJson(ex, 200, "{\"googleClientId\":" + JsonUtil.quote(clientId) + "}");
    }

    private static void handleGoogleLogin(HttpExchange ex) throws IOException, SQLException {
        Map<String, String> body = JsonUtil.parseFlatObject(readBody(ex));
        String idToken = body.getOrDefault("idToken", "").trim();
        String fallbackEmail = body.getOrDefault("email", "").trim();
        String fallbackPass = body.getOrDefault("password", "");

        String allowedEmail = OWNER_EMAIL;
        String clientId = ENV_GOOGLE_CLIENT_ID;
        String dbPassword = "";
        try (Connection conn = Db.getConnection();
             PreparedStatement ps = conn.prepareStatement("SELECT password_hash, google_email, google_client_id FROM admin_users WHERE id = 1");
             ResultSet rs = ps.executeQuery()) {
            if (rs.next()) {
                dbPassword = rs.getString("password_hash");
                String dbEmail = rs.getString("google_email");
                if (dbEmail != null && !dbEmail.isBlank()) {
                    allowedEmail = dbEmail.trim();
                }
                String dbClientId = rs.getString("google_client_id");
                if (dbClientId != null && !dbClientId.isBlank()) {
                    clientId = dbClientId.trim();
                }
            }
        } catch (SQLException ignored) {
            // Fall back to OWNER_EMAIL + ENV_GOOGLE_CLIENT_ID if MySQL is not yet configured
        }

        String verifiedEmail = "";
        if (!idToken.isEmpty()) {
            try {
                HttpRequest req = HttpRequest.newBuilder()
                    .uri(URI.create("https://oauth2.googleapis.com/tokeninfo?id_token=" + URLEncoder.encode(idToken, StandardCharsets.UTF_8)))
                    .GET()
                    .build();
                HttpResponse<String> resp = HTTP.send(req, HttpResponse.BodyHandlers.ofString());
                if (resp.statusCode() == 200) {
                    Map<String, String> info = JsonUtil.parseFlatObject(resp.body());
                    String aud = info.getOrDefault("aud", "");
                    String emailVerified = info.getOrDefault("email_verified", "");
                    if ("true".equalsIgnoreCase(emailVerified) && (clientId.isEmpty() || clientId.equals(aud))) {
                        verifiedEmail = info.getOrDefault("email", "");
                    }
                }
            } catch (Exception ignored) {
            }
        } else if (clientId.isEmpty() && !fallbackEmail.isEmpty() && fallbackPass.equals(dbPassword)) {
            verifiedEmail = fallbackEmail;
        }

        if (!verifiedEmail.isEmpty()
                && verifiedEmail.equalsIgnoreCase(OWNER_EMAIL)
                && verifiedEmail.equalsIgnoreCase(allowedEmail)) {
            String token = UUID.randomUUID().toString();
            persistToken(token);
            sendJson(ex, 200, "{\"token\":" + JsonUtil.quote(token) + ",\"email\":" + JsonUtil.quote(verifiedEmail) + "}");
            return;
        }
        sendJson(ex, 401, "{\"error\":\"Access denied. Only " + OWNER_EMAIL + " is authorized.\"}");
    }

    private static void handleGetAuthSettings(HttpExchange ex) throws IOException {
        try (Connection conn = Db.getConnection();
             PreparedStatement ps = conn.prepareStatement("SELECT username, google_email, google_client_id FROM admin_users WHERE id = 1");
             ResultSet rs = ps.executeQuery()) {
            if (rs.next()) {
                String json = "{" +
                    "\"username\":" + JsonUtil.quote(rs.getString("username")) + "," +
                    "\"googleEmail\":" + JsonUtil.quote(rs.getString("google_email")) + "," +
                    "\"googleClientId\":" + JsonUtil.quote(rs.getString("google_client_id")) +
                    "}";
                sendJson(ex, 200, json);
                return;
            }
        } catch (SQLException ignored) {
        }
        String fallback = "{" +
            "\"username\":\"admin\"," +
            "\"googleEmail\":" + JsonUtil.quote(OWNER_EMAIL) + "," +
            "\"googleClientId\":" + JsonUtil.quote(ENV_GOOGLE_CLIENT_ID) +
            "}";
        sendJson(ex, 200, fallback);
    }

    private static void handleUpdateCredentials(HttpExchange ex) throws IOException, SQLException {
        Map<String, String> body = JsonUtil.parseFlatObject(readBody(ex));
        String u = body.getOrDefault("username", "").trim();
        String p = body.getOrDefault("password", "");
        if (u.isEmpty() || p.length() < 4) {
            sendJson(ex, 400, "{\"error\":\"Username required and password min 4 chars\"}");
            return;
        }
        try (Connection conn = Db.getConnection();
             PreparedStatement ps = conn.prepareStatement("UPDATE admin_users SET username = ?, password_hash = ? WHERE id = 1")) {
            ps.setString(1, u);
            ps.setString(2, p);
            ps.executeUpdate();
        }
        sendJson(ex, 200, "{\"updated\":true}");
    }

    private static void handleUpdateGoogleSettings(HttpExchange ex) throws IOException, SQLException {
        Map<String, String> body = JsonUtil.parseFlatObject(readBody(ex));
        String email = body.getOrDefault("googleEmail", "").trim();
        String clientId = body.getOrDefault("googleClientId", "").trim();
        if (email.isEmpty()) {
            sendJson(ex, 400, "{\"error\":\"Allowed Google email required\"}");
            return;
        }
        try (Connection conn = Db.getConnection();
             PreparedStatement ps = conn.prepareStatement("UPDATE admin_users SET google_email = ?, google_client_id = ? WHERE id = 1")) {
            ps.setString(1, email);
            ps.setString(2, clientId);
            ps.executeUpdate();
        }
        sendJson(ex, 200, "{\"updated\":true}");
    }

    private static void handleGetPortfolio(HttpExchange ex) throws IOException {
        try (Connection conn = Db.getConnection();
             PreparedStatement ps = conn.prepareStatement("SELECT data_json FROM portfolio_state WHERE id = 1");
             ResultSet rs = ps.executeQuery()) {
            if (rs.next()) {
                sendJson(ex, 200, rs.getString("data_json"));
                return;
            }
        } catch (SQLException ignored) {
        }
        if (Files.exists(SHARED_STATE_FILE)) {
            sendJson(ex, 200, Files.readString(SHARED_STATE_FILE, StandardCharsets.UTF_8));
        } else {
            sendJson(ex, 200, "null");
        }
    }

    private static void handleSavePortfolio(HttpExchange ex) throws IOException {
        String body = readBody(ex);
        if (body.isBlank()) {
            sendJson(ex, 400, "{\"error\":\"Empty payload\"}");
            return;
        }
        Files.writeString(SHARED_STATE_FILE, body, StandardCharsets.UTF_8);
        try (Connection conn = Db.getConnection();
             PreparedStatement ps = conn.prepareStatement(
                 "INSERT INTO portfolio_state (id, data_json) VALUES (1, ?) " +
                 "ON DUPLICATE KEY UPDATE data_json = VALUES(data_json)")) {
            ps.setString(1, body);
            ps.executeUpdate();
        } catch (SQLException ignored) {
        }
        sendJson(ex, 200, "{\"saved\":true}");
    }

    private static void handleResetPortfolio(HttpExchange ex) throws IOException {
        Files.deleteIfExists(SHARED_STATE_FILE);
        try (Connection conn = Db.getConnection();
             PreparedStatement ps = conn.prepareStatement("DELETE FROM portfolio_state WHERE id = 1")) {
            ps.executeUpdate();
        } catch (SQLException ignored) {
        }
        sendJson(ex, 200, "{\"reset\":true}");
    }

    private static void handleGetMessages(HttpExchange ex) throws IOException {
        StringBuilder sb = new StringBuilder("[");
        try (Connection conn = Db.getConnection();
             PreparedStatement ps = conn.prepareStatement(
                 "SELECT id, sender_name, sender_email, subject, message, is_read, created_at FROM contact_messages ORDER BY created_at DESC");
             ResultSet rs = ps.executeQuery()) {
            boolean first = true;
            while (rs.next()) {
                if (!first) sb.append(',');
                first = false;
                Timestamp ts = rs.getTimestamp("created_at");
                String iso = ts != null ? ts.toInstant().toString() : "";
                sb.append('{')
                  .append("\"id\":").append(JsonUtil.quote(rs.getString("id"))).append(',')
                  .append("\"name\":").append(JsonUtil.quote(rs.getString("sender_name"))).append(',')
                  .append("\"email\":").append(JsonUtil.quote(rs.getString("sender_email"))).append(',')
                  .append("\"subject\":").append(JsonUtil.quote(rs.getString("subject"))).append(',')
                  .append("\"message\":").append(JsonUtil.quote(rs.getString("message"))).append(',')
                  .append("\"read\":").append(rs.getBoolean("is_read")).append(',')
                  .append("\"createdAt\":").append(JsonUtil.quote(iso))
                  .append('}');
            }
            sb.append(']');
            sendJson(ex, 200, sb.toString());
            return;
        } catch (SQLException ignored) {
        }
        if (Files.exists(SHARED_MESSAGES_FILE)) {
            sendJson(ex, 200, Files.readString(SHARED_MESSAGES_FILE, StandardCharsets.UTF_8));
        } else {
            sendJson(ex, 200, "[]");
        }
    }

    private static void handleMarkMessageRead(HttpExchange ex, String id) throws IOException, SQLException {
        Map<String, String> body = JsonUtil.parseFlatObject(readBody(ex));
        boolean read = !"false".equalsIgnoreCase(body.getOrDefault("read", "true"));
        try (Connection conn = Db.getConnection();
             PreparedStatement ps = conn.prepareStatement("UPDATE contact_messages SET is_read = ? WHERE id = ?")) {
            ps.setBoolean(1, read);
            ps.setString(2, id);
            ps.executeUpdate();
        }
        sendJson(ex, 200, "{\"updated\":true}");
    }

    private static void handleDeleteMessage(HttpExchange ex, String id) throws IOException, SQLException {
        try (Connection conn = Db.getConnection();
             PreparedStatement ps = conn.prepareStatement("DELETE FROM contact_messages WHERE id = ?")) {
            ps.setString(1, id);
            ps.executeUpdate();
        }
        sendJson(ex, 200, "{\"deleted\":true}");
    }

    private static boolean requireAuth(HttpExchange ex) throws IOException {
        String auth = ex.getRequestHeaders().getFirst("Authorization");
        if (auth != null && auth.startsWith("Bearer ")) {
            String token = auth.substring(7).trim();
            if (VALID_TOKENS.contains(token)) {
                return true;
            }
        }
        sendJson(ex, 401, "{\"error\":\"Unauthorized\"}");
        return false;
    }

    private static void handleStatic(HttpExchange ex) throws IOException {
        if (!"GET".equalsIgnoreCase(ex.getRequestMethod())) {
            ex.sendResponseHeaders(405, -1);
            return;
        }

        String rawPath = ex.getRequestURI().getPath();
        if ("/".equals(rawPath)) rawPath = "/index.html";
        if (rawPath.startsWith("/")) rawPath = rawPath.substring(1);

        // Block direct access to backend source/out/scripts
        if (rawPath.startsWith("backend/") || rawPath.endsWith(".ps1")) {
            ex.sendResponseHeaders(403, -1);
            return;
        }

        Path target = WEB_ROOT.resolve(rawPath).normalize();
        if (!target.startsWith(WEB_ROOT) || Files.isDirectory(target) || !Files.exists(target)) {
            byte[] notFound = "404 Not Found".getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(404, notFound.length);
            try (OutputStream os = ex.getResponseBody()) {
                os.write(notFound);
            }
            return;
        }

        String mime = guessMime(target.toString());
        byte[] bytes = Files.readAllBytes(target);
        ex.getResponseHeaders().set("Content-Type", mime);
        ex.sendResponseHeaders(200, bytes.length);
        try (OutputStream os = ex.getResponseBody()) {
            os.write(bytes);
        }
    }

    private static String guessMime(String name) {
        String lower = name.toLowerCase();
        if (lower.endsWith(".html")) return "text/html; charset=utf-8";
        if (lower.endsWith(".css")) return "text/css; charset=utf-8";
        if (lower.endsWith(".js")) return "application/javascript; charset=utf-8";
        if (lower.endsWith(".json")) return "application/json; charset=utf-8";
        if (lower.endsWith(".png")) return "image/png";
        if (lower.endsWith(".jpg") || lower.endsWith(".jpeg")) return "image/jpeg";
        if (lower.endsWith(".svg")) return "image/svg+xml";
        return "application/octet-stream";
    }

    private static void addCors(Headers h) {
        h.set("Access-Control-Allow-Origin", "*");
        h.set("Access-Control-Allow-Methods", "GET, POST, PUT, PATCH, DELETE, OPTIONS");
        h.set("Access-Control-Allow-Headers", "Content-Type, Authorization");
    }

    private static String readBody(HttpExchange ex) throws IOException {
        try (InputStream is = ex.getRequestBody()) {
            return new String(is.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private static void sendJson(HttpExchange ex, int status, String json) throws IOException {
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        ex.sendResponseHeaders(status, bytes.length);
        try (OutputStream os = ex.getResponseBody()) {
            os.write(bytes);
        }
    }
}
