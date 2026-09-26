package dev.learning.blog.redis;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/** 每条命令一个短连接，便于看清 Java -> RESP -> C++；正式模式使用 Lettuce。 */
public final class RespConnection {
    private final String host;
    private final int port;
    private final int timeoutMillis;
    public RespConnection(String host, int port, int timeoutMillis) {
        this.host = host; this.port = port; this.timeoutMillis = timeoutMillis;
    }
    public Object execute(String... args) {
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress(host, port), timeoutMillis);
            socket.setSoTimeout(timeoutMillis);
            OutputStream out = new BufferedOutputStream(socket.getOutputStream());
            out.write(("*" + args.length + "\r\n").getBytes(StandardCharsets.US_ASCII));
            for (String arg : args) {
                byte[] bytes = arg.getBytes(StandardCharsets.UTF_8);
                out.write(("$" + bytes.length + "\r\n").getBytes(StandardCharsets.US_ASCII));
                out.write(bytes); out.write('\r'); out.write('\n');
            }
            out.flush();
            return read(new BufferedInputStream(socket.getInputStream()), 0);
        } catch (IOException | NumberFormatException e) { throw new IllegalStateException("Redis RESP request failed", e); }
    }
    private static String line(InputStream in) throws IOException {
        var bytes = new ByteArrayOutputStream();
        for (int n = 0; n < 1024; n++) {
            int ch = in.read();
            if (ch == -1) throw new EOFException("Redis closed connection");
            if (ch == '\r') { if (in.read() != '\n') throw new IOException("Invalid RESP line"); return bytes.toString(StandardCharsets.UTF_8); }
            bytes.write(ch);
        }
        throw new IOException("RESP line too long");
    }
    private static Object read(InputStream in, int depth) throws IOException {
        if (depth > 4) throw new IOException("RESP nesting too deep");
        int type = in.read();
        if (type == -1) throw new EOFException("Missing response");
        String value = line(in);
        return switch (type) {
            case '+' -> value;
            case '-' -> throw new IOException("Redis error: " + value);
            case ':' -> Long.parseLong(value);
            case '$' -> {
                int length = Integer.parseInt(value);
                if (length == -1) yield null;
                if (length < 0 || length > 8 * 1024 * 1024) throw new IOException("Invalid bulk length");
                byte[] data = in.readNBytes(length);
                if (data.length != length || in.read() != '\r' || in.read() != '\n') throw new EOFException("Incomplete bulk");
                yield new String(data, StandardCharsets.UTF_8);
            }
            case '*' -> {
                int count = Integer.parseInt(value);
                if (count < 0 || count > 1024) throw new IOException("Invalid array length");
                List<Object> array = new ArrayList<>();
                for (int i = 0; i < count; i++) array.add(read(in, depth + 1));
                yield array;
            }
            default -> throw new IOException("Unknown RESP response type");
        };
    }
}
