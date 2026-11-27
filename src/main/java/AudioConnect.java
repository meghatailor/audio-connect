import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.Executors;

/** Small dependency-free local server for Audio Connect. */
public class AudioConnect {
    static final int PORT = 8080;

    // username -> PBKDF2 digest
    static final Map<String, String> users = new ConcurrentHashMap<>();

    // token -> username
    static final Map<String, String> sessions = new ConcurrentHashMap<>();

    static final Map<String, Room> rooms = new ConcurrentHashMap<>();
    static final Map<String, Signal> signals = new ConcurrentHashMap<>();
    static final Map<String, Waiter> waiting = new ConcurrentHashMap<>();
    static final Map<String, Long> lastPoll = new ConcurrentHashMap<>();

    static final Set<String> INTERESTS = Set.of(
            "Technology & Coding",
            "Movies & Web Series",
            "Sports",
            "Music",
            "Books & Learning",
            "Travel & Food",
            "Anyone / Random"
    );

    record Waiter(String user, String interest, boolean group, long since) {
    }

    static class Room {
        String id;
        String interest;
        final LinkedHashSet<String> members = new LinkedHashSet<>();
        final Map<String, String> status = new ConcurrentHashMap<>();
        long created = System.currentTimeMillis();

        Room(String id, String interest) {
            this.id = id;
            this.interest = interest;
        }

        synchronized void add(String user) {
            members.add(user);
            status.put(user, "In Talk");
        }
    }

    static class Signal {
        final Queue<Map<String, Object>> q = new ConcurrentLinkedQueue<>();
    }

    public static void main(String[] args) throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress(PORT), 0);
        server.createContext("/api/", AudioConnect::api);
        server.createContext("/", AudioConnect::staticFile);
        server.setExecutor(Executors.newCachedThreadPool());
        server.start();

        System.out.println("Audio Connect running at http://localhost:" + PORT);
    }

    static void api(HttpExchange exchange) throws IOException {
        cors(exchange);

        if (exchange.getRequestMethod().equals("OPTIONS")) {
            exchange.sendResponseHeaders(204, -1);
            return;
        }

        try {
            String path = exchange.getRequestURI().getPath();
            String method = exchange.getRequestMethod();
            Map<String, Object> requestBody = body(exchange);

            String token = exchange.getRequestHeaders().getFirst("Authorization");
            if (token != null) {
                token = token.replace("Bearer ", "");
            }

            String currentUser = token == null ? null : sessions.get(token);

            if (path.equals("/api/register") && method.equals("POST")) {
                String username = str(requestBody, "username").trim().toLowerCase();
                String password = str(requestBody, "password");

                if (username.length() < 3 || password.length() < 6) {
                    throw new HttpErr(
                            400,
                            "Use a username of 3+ characters and password of 6+."
                    );
                }

                if (users.putIfAbsent(username, hash(password)) != null) {
                    throw new HttpErr(409, "That username is already taken.");
                }

                json(exchange, 200, Map.of(
                        "token", session(username),
                        "username", username
                ));
                return;
            }

            if (path.equals("/api/login") && method.equals("POST")) {
                String username = str(requestBody, "username").trim().toLowerCase();
                String password = str(requestBody, "password");
                String storedHash = users.get(username);

                if (storedHash == null || !verify(password, storedHash)) {
                    throw new HttpErr(401, "Username or password is incorrect.");
                }

                json(exchange, 200, Map.of(
                        "token", session(username),
                        "username", username
                ));
                return;
            }

            if (currentUser == null) {
                throw new HttpErr(401, "Please log in first.");
            }

            if (path.equals("/api/start") && method.equals("POST")) {
                String interest = str(requestBody, "interest");
                boolean group = Boolean.TRUE.equals(requestBody.get("group"));

                if (!INTERESTS.contains(interest)) {
                    throw new HttpErr(400, "Choose an available interest.");
                }

                leave(currentUser);
                Room room = findRoom(currentUser, interest, group);

                if (room == null) {
                    waiting.put(
                            currentUser,
                            new Waiter(currentUser, interest, group, System.currentTimeMillis())
                    );
                }

                json(exchange, 200, Map.of("ok", true));
                return;
            }

            if (path.equals("/api/leave")) {
                leave(currentUser);
                json(exchange, 200, Map.of("ok", true));
                return;
            }

            if (path.equals("/api/poll")) {
                lastPoll.put(currentUser, System.currentTimeMillis());

                Room room = roomOf(currentUser);
                List<Map<String, String>> peers = new ArrayList<>();
                String roomId = "";
                String interest = "";
                String status = "Waiting";

                if (room != null) {
                    roomId = room.id;
                    interest = room.interest;
                    status = room.status.getOrDefault(currentUser, "In Talk");

                    synchronized (room) {
                        for (String peer : room.members) {
                            if (!peer.equals(currentUser)) {
                                peers.add(Map.of(
                                        "id", peer,
                                        "status", room.status.getOrDefault(peer, "In Talk")
                                ));
                            }
                        }
                    }
                }

                Signal signal = signals.computeIfAbsent(currentUser, key -> new Signal());
                List<Map<String, Object>> messages = new ArrayList<>();
                Map<String, Object> message;

                while ((message = signal.q.poll()) != null) {
                    messages.add(message);
                }

                json(exchange, 200, Map.of(
                        "status", status,
                        "room", roomId,
                        "interest", interest,
                        "peers", peers,
                        "signals", messages
                ));
                return;
            }

            if (path.equals("/api/signal") && method.equals("POST")) {
                String recipient = str(requestBody, "to");

                if (!isPeer(currentUser, recipient)) {
                    throw new HttpErr(403, "That person is not in your call.");
                }

                Map<String, Object> message = new HashMap<>();
                message.put("from", currentUser);
                message.put("kind", str(requestBody, "kind"));
                message.put("data", requestBody.get("data"));

                signals.computeIfAbsent(recipient, key -> new Signal()).q.add(message);
                json(exchange, 200, Map.of("ok", true));
                return;
            }

            if (path.equals("/api/interests")) {
                List<Map<String, Object>> result = new ArrayList<>();

                for (String interest : INTERESTS) {
                    long waitingCount = waiting.values().stream()
                            .filter(waiter -> waiter.interest.equals(interest))
                            .count();

                    long talkingCount = rooms.values().stream()
                            .filter(room -> room.interest.equals(interest))
                            .mapToLong(room -> room.members.size())
                            .sum();

                    result.add(Map.of(
                            "name", interest,
                            "waiting", waitingCount,
                            "talking", talkingCount
                    ));
                }

                json(exchange, 200, result);
                return;
            }

            throw new HttpErr(404, "Not found.");
        } catch (HttpErr error) {
            json(exchange, error.code, Map.of("error", error.getMessage()));
        } catch (Exception error) {
            error.printStackTrace();
            json(exchange, 500, Map.of("error", "Server error."));
        }
    }

    static synchronized Room findRoom(String user, String interest, boolean group) {
        long now = System.currentTimeMillis();
        waiting.entrySet().removeIf(entry -> now - entry.getValue().since > 120000);

        if (group) {
            for (Room room : rooms.values()) {
                if (room.interest.equals(interest)
                        && room.members.size() < 3
                        && now - room.created < 30000) {
                    room.add(user);
                    return room;
                }
            }
        }

        for (Waiter waiter : waiting.values()) {
            boolean sameMode = (!group && !waiter.group) || (group && waiter.group);

            if (!waiter.user.equals(user)
                    && waiter.interest.equals(interest)
                    && sameMode
                    && waiting.remove(waiter.user, waiter)) {
                Room room = new Room(UUID.randomUUID().toString(), interest);
                room.add(waiter.user);
                room.add(user);
                rooms.put(room.id, room);
                return room;
            }
        }

        return null;
    }

    static synchronized void leave(String user) {
        waiting.remove(user);
        Room room = roomOf(user);

        if (room != null) {
            synchronized (room) {
                room.members.remove(user);
                room.status.remove(user);

                if (room.members.isEmpty()) {
                    rooms.remove(room.id);
                }
            }
        }

        signals.remove(user);
    }

    static Room roomOf(String user) {
        for (Room room : rooms.values()) {
            if (room.members.contains(user)) {
                return room;
            }
        }

        return null;
    }

    static boolean isPeer(String firstUser, String secondUser) {
        Room room = roomOf(firstUser);
        return room != null && room.members.contains(secondUser);
    }

    static String session(String username) {
        String token = UUID.randomUUID().toString();
        sessions.put(token, username);
        return token;
    }

    static String hash(String password) throws Exception {
        byte[] salt = new byte[16];
        new SecureRandom().nextBytes(salt);

        byte[] hashedPassword = derive(password, salt);
        return Base64.getEncoder().encodeToString(salt)
                + ":"
                + Base64.getEncoder().encodeToString(hashedPassword);
    }

    static boolean verify(String password, String storedHash) throws Exception {
        String[] parts = storedHash.split(":");
        byte[] salt = Base64.getDecoder().decode(parts[0]);
        byte[] expectedHash = Base64.getDecoder().decode(parts[1]);
        byte[] actualHash = derive(password, salt);

        return MessageDigest.isEqual(actualHash, expectedHash);
    }

    static byte[] derive(String password, byte[] salt) throws Exception {
        var specification = new javax.crypto.spec.PBEKeySpec(
                password.toCharArray(),
                salt,
                120000,
                256
        );

        return javax.crypto.SecretKeyFactory
                .getInstance("PBKDF2WithHmacSHA256")
                .generateSecret(specification)
                .getEncoded();
    }

    static class HttpErr extends RuntimeException {
        int code;

        HttpErr(int code, String message) {
            super(message);
            this.code = code;
        }
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> body(HttpExchange exchange) throws Exception {
        String request = new String(
                exchange.getRequestBody().readAllBytes(),
                StandardCharsets.UTF_8
        );

        if (request.isBlank()) {
            return new HashMap<>();
        }

        return (Map<String, Object>) new Parser(request).value();
    }

    static String str(Map<String, Object> map, String key) {
        Object value = map.get(key);
        return value == null ? "" : value.toString();
    }

    static void cors(HttpExchange exchange) {
        exchange.getResponseHeaders().set("Access-Control-Allow-Origin", "*");
        exchange.getResponseHeaders().set(
                "Access-Control-Allow-Headers",
                "Authorization, Content-Type"
        );
        exchange.getResponseHeaders().set(
                "Access-Control-Allow-Methods",
                "GET, POST, OPTIONS"
        );
    }

    static void json(HttpExchange exchange, int code, Object value) throws IOException {
        byte[] bytes = stringify(value).getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set(
                "Content-Type",
                "application/json; charset=utf-8"
        );
        exchange.sendResponseHeaders(code, bytes.length);
        exchange.getResponseBody().write(bytes);
        exchange.close();
    }

    static void staticFile(HttpExchange exchange) throws IOException {
        String requestPath = exchange.getRequestURI().getPath();

        if (requestPath.equals("/")) {
            requestPath = "/index.html";
        }

        Path staticDirectory = Path.of("src/main/resources/static");
        Path file = Path.of("src/main/resources/static" + requestPath).normalize();

        if (!file.startsWith(staticDirectory) || !Files.isRegularFile(file)) {
            exchange.sendResponseHeaders(404, -1);
            return;
        }

        byte[] bytes = Files.readAllBytes(file);
        String contentType = requestPath.endsWith(".html")
                ? "text/html; charset=utf-8"
                : "text/plain";

        exchange.getResponseHeaders().set("Content-Type", contentType);
        exchange.sendResponseHeaders(200, bytes.length);
        exchange.getResponseBody().write(bytes);
        exchange.close();
    }

    static String stringify(Object value) {
        if (value == null) {
            return "null";
        }

        if (value instanceof String string) {
            return "\""
                    + string.replace("\\", "\\\\")
                            .replace("\"", "\\\"")
                            .replace("\n", "\\n")
                            .replace("\r", "\\r")
                    + "\"";
        }

        if (value instanceof Number || value instanceof Boolean) {
            return value.toString();
        }

        if (value instanceof Map<?, ?> map) {
            List<String> entries = new ArrayList<>();
            map.forEach((key, item) -> entries.add(
                    stringify(key.toString()) + ":" + stringify(item)
            ));
            return "{" + String.join(",", entries) + "}";
        }

        if (value instanceof Collection<?> collection) {
            List<String> items = new ArrayList<>();
            collection.forEach(item -> items.add(stringify(item)));
            return "[" + String.join(",", items) + "]";
        }

        return stringify(value.toString());
    }

    static class Parser {
        String source;
        int index;

        Parser(String source) {
            this.source = source;
        }

        Object value() {
            ws();
            char current = source.charAt(index);

            if (current == '{') {
                index++;
                Map<String, Object> map = new LinkedHashMap<>();
                ws();

                while (source.charAt(index) != '}') {
                    String key = (String) value();
                    ws();
                    index++;

                    Object item = value();
                    map.put(key, item);
                    ws();

                    if (source.charAt(index) == ',') {
                        index++;
                        ws();
                    } else {
                        break;
                    }
                }

                index++;
                return map;
            }

            if (current == '[') {
                index++;
                List<Object> items = new ArrayList<>();
                ws();

                while (source.charAt(index) != ']') {
                    items.add(value());
                    ws();

                    if (source.charAt(index) == ',') {
                        index++;
                        ws();
                    } else {
                        break;
                    }
                }

                index++;
                return items;
            }

            if (current == '"') {
                index++;
                StringBuilder result = new StringBuilder();

                while (index < source.length() && source.charAt(index) != '"') {
                    char character = source.charAt(index++);

                    if (character == '\\' && index < source.length()) {
                        char escaped = source.charAt(index++);

                        if (escaped == 'n') {
                            result.append('\n');
                        } else if (escaped == 'r') {
                            result.append('\r');
                        } else {
                            result.append(escaped);
                        }
                    } else {
                        result.append(character);
                    }
                }

                index++;
                return result.toString();
            }

            int start = index;
            while (index < source.length()
                    && ",}:] \r\n".indexOf(source.charAt(index)) < 0) {
                index++;
            }

            String token = source.substring(start, index);

            if (token.equals("true")) {
                return true;
            }
            if (token.equals("false")) {
                return false;
            }
            if (token.equals("null")) {
                return null;
            }

            return token;
        }

        void ws() {
            while (index < source.length() && Character.isWhitespace(source.charAt(index))) {
                index++;
            }
        }
    }
}
