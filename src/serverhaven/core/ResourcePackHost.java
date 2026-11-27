package serverhaven.core;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Serves resource packs to players over HTTP. */
public final class ResourcePackHost {
    /** The port tried first. */
    public static final int PREFERRED_PORT = 8099;
    /** Every address this host serves starts with this. */
    public static final String PATH = "/serverhaven-pack/";
    private static final int PORTS_TO_TRY = 20;
    private static final int MAX_LINE = 8192;
    private static final int MAX_HEADERS = 100;
    private static final int MAX_BODY_TO_SKIP = 64 * 1024;
    private static final int READ_TIMEOUT_MS = 15_000;
    private static final SecureRandom RANDOM = new SecureRandom();

    private static final Map<String, Path> SERVED = new HashMap<>();
    private static final Set<Socket> CONNECTIONS = new HashSet<>();
    private static ServerSocket listener;
    private static ExecutorService pool;

    private ResourcePackHost() {}

    /** One published pack. */
    public static final class Handle implements AutoCloseable {
        private final String token;
        private final int port;

        private Handle(String token, int port) {
            this.token = token;
            this.port = port;
        }

        /** The port the host listens on. */
        public int port() {
            return port;
        }

        /** The path of the pack's web address, e.g. /serverhaven-pack/3f9c....zip */
        public String path() {
            return PATH + token + ".zip";
        }

        @Override
        public void close() {
            release(token);
        }
    }

    /** Starts serving {@code zip} (starting the host if it isn't running) and says where it can be fetched. */
    public static synchronized Handle publish(Path zip) throws IOException {
        if (!Files.isRegularFile(zip)) {
            throw new IOException(zip + " doesn't exist.");
        }
        if (listener == null) {
            start();
        }
        byte[] random = new byte[16];
        RANDOM.nextBytes(random);
        String token = HexFormat.of().formatHex(random);
        SERVED.put(token, zip);
        return new Handle(token, listener.getLocalPort());
    }

    /** True while the host is listening, which is only while some published pack is in use. */
    public static synchronized boolean isRunning() {
        return listener != null;
    }

    private static synchronized void release(String token) {
        if (SERVED.remove(token) != null && SERVED.isEmpty() && listener != null) {
            ServerSocket closing = listener;
            listener = null;
            pool.shutdownNow();
            pool = null;
            try {
                closing.close();
            } catch (IOException ignored) { }
            for (Socket s : CONNECTIONS) {
                try {
                    s.close();
                } catch (IOException ignored) { }
            }
            CONNECTIONS.clear();
        }
    }

    private static void start() throws IOException {
        IOException last = null;
        ServerSocket server = null;
        for (int i = 0; i <= PORTS_TO_TRY && server == null; i++) {
            int port = i < PORTS_TO_TRY ? PREFERRED_PORT + i : 0;
            ServerSocket candidate = new ServerSocket();
            try {
                candidate.setReuseAddress(false);
                candidate.bind(new InetSocketAddress(port), 16);
                server = candidate;
            } catch (IOException e) {
                last = e;
                candidate.close();
            }
        }
        if (server == null) {
            throw new IOException("Couldn't open a port to share the resource pack on: " + last.getMessage(), last);
        }
        ExecutorService workers = Executors.newCachedThreadPool(r -> {
            Thread t = new Thread(r, "resource-pack-host");
            t.setDaemon(true);
            return t;
        });
        ServerSocket accepting = server;
        Thread acceptor = new Thread(() -> acceptLoop(accepting, workers), "resource-pack-host-accept");
        acceptor.setDaemon(true);
        listener = server;
        pool = workers;
        acceptor.start();
    }

    private static void acceptLoop(ServerSocket server, ExecutorService workers) {
        while (!server.isClosed()) {
            try {
                Socket client = server.accept();
                synchronized (ResourcePackHost.class) {
                    if (listener != server) {
                        client.close();
                        return;
                    }
                    CONNECTIONS.add(client);
                }
                workers.execute(() -> serve(client));
            } catch (IOException e) {
                if (server.isClosed()) {
                    return;
                }
            } catch (RuntimeException e) {
                return;
            }
        }
    }

    private static void serve(Socket client) {
        try (client) {
            client.setSoTimeout(READ_TIMEOUT_MS);
            InputStream in = new BufferedInputStream(client.getInputStream());
            OutputStream out = client.getOutputStream();

            String requestLine = readLine(in);
            if (requestLine == null || requestLine.isEmpty()) {
                return;
            }
            long bodyLength = 0;
            int headers = 0;
            for (String line; (line = readLine(in)) != null && !line.isEmpty(); ) {
                if (++headers > MAX_HEADERS) {
                    respond(out, 431, "Request Header Fields Too Large", null, -1, false);
                    return;
                }
                if (line.regionMatches(true, 0, "content-length:", 0, 15)) {
                    try {
                        bodyLength = Long.parseLong(line.substring(15).strip());
                    } catch (NumberFormatException ignored) {
                        bodyLength = 0;
                    }
                }
            }
            if (headers == 0 && !requestLine.contains(" ")) {
                respond(out, 400, "Bad Request", null, -1, false);
                return;
            }
            for (long left = Math.min(bodyLength, MAX_BODY_TO_SKIP); left > 0; left--) {
                if (in.read() < 0) {
                    break;
                }
            }

            String[] parts = requestLine.split(" ");
            if (parts.length < 2) {
                respond(out, 400, "Bad Request", null, -1, false);
                return;
            }
            String method = parts[0].toUpperCase(Locale.ROOT);
            if (!method.equals("GET") && !method.equals("HEAD")) {
                respond(out, 405, "Method Not Allowed", null, -1, false);
                return;
            }
            Path file = lookup(pathOf(parts[1]));
            if (file == null || !Files.isRegularFile(file)) {
                respond(out, 404, "Not Found", null, -1, false);
                return;
            }
            long size = Files.size(file);
            respond(out, 200, "OK", "application/zip", size, method.equals("GET"));
            if (method.equals("GET")) {
                try (InputStream data = Files.newInputStream(file)) {
                    data.transferTo(out);
                }
            }
            out.flush();
        } catch (IOException | RuntimeException ignored) { } finally {
            synchronized (ResourcePackHost.class) {
                CONNECTIONS.remove(client);
            }
        }
    }

    /** The path part of a request target: no scheme and host (proxy style), query or fragment. */
    private static String pathOf(String target) {
        String t = target;
        int scheme = t.indexOf("://");
        if (scheme > 0 && scheme < 6) {
            int slash = t.indexOf('/', scheme + 3);
            t = slash < 0 ? "/" : t.substring(slash);
        }
        int cut = t.length();
        for (char c : new char[] {'?', '#'}) {
            int i = t.indexOf(c);
            if (i >= 0 && i < cut) {
                cut = i;
            }
        }
        return t.substring(0, cut);
    }

    private static void respond(OutputStream out, int status, String reason, String type, long length, boolean bodyFollows)
            throws IOException {
        StringBuilder head = new StringBuilder("HTTP/1.1 ").append(status).append(' ').append(reason).append("\r\n");
        if (type != null) {
            head.append("Content-Type: ").append(type).append("\r\n");
        }
        head.append("Content-Length: ").append(Math.max(length, 0)).append("\r\n");
        if (status == 405) {
            head.append("Allow: GET, HEAD\r\n");
        }
        head.append("Connection: close\r\n\r\n");
        out.write(head.toString().getBytes(StandardCharsets.ISO_8859_1));
        if (!bodyFollows) {
            out.flush();
        }
    }

    /** One line of the request, without its line ending; null at the end of the stream; refuses absurdly long ones. */
    private static String readLine(InputStream in) throws IOException {
        ByteArrayOutputStream line = new ByteArrayOutputStream();
        for (int b; (b = in.read()) >= 0; ) {
            if (b == '\n') {
                byte[] bytes = line.toByteArray();
                int n = bytes.length > 0 && bytes[bytes.length - 1] == '\r' ? bytes.length - 1 : bytes.length;
                return new String(bytes, 0, n, StandardCharsets.ISO_8859_1);
            }
            line.write(b);
            if (line.size() > MAX_LINE) {
                throw new IOException("request line too long");
            }
        }
        return line.size() == 0 ? null : line.toString(StandardCharsets.ISO_8859_1);
    }

    private static synchronized Path lookup(String requestPath) {
        if (requestPath == null || !requestPath.startsWith(PATH) || !requestPath.endsWith(".zip")) {
            return null;
        }
        return SERVED.get(requestPath.substring(PATH.length(), requestPath.length() - ".zip".length()));
    }
}
