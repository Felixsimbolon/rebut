package io.github.felixsimbolon.rebut.demo.docker;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.StandardProtocolFamily;
import java.net.UnixDomainSocketAddress;
import java.nio.ByteBuffer;
import java.nio.channels.ServerSocketChannel;
import java.nio.channels.SocketChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Function;

/** Answers on a unix socket like the Docker engine would, and remembers the request lines it was sent. */
final class FakeDocker implements AutoCloseable {

    private final Path dir;
    private final Path socket;
    private final ServerSocketChannel server;
    private final List<String> requests = new CopyOnWriteArrayList<>();

    /** {@code answer} gets the request line, such as "POST /containers/abc/kill?signal=SIGKILL", and returns the raw HTTP reply. */
    FakeDocker(Function<String, String> answer) throws IOException {
        dir = Files.createTempDirectory("fake-docker");
        socket = dir.resolve("d.sock");
        server = ServerSocketChannel.open(StandardProtocolFamily.UNIX);
        server.bind(UnixDomainSocketAddress.of(socket));
        Thread.ofVirtual().start(() -> {
            while (server.isOpen()) {
                try (SocketChannel client = server.accept()) {
                    String request = readRequest(client);
                    String requestLine = request.substring(0, request.indexOf("\r\n"));
                    requests.add(requestLine);
                    client.write(ByteBuffer.wrap(answer.apply(requestLine).getBytes(StandardCharsets.ISO_8859_1)));
                } catch (IOException e) {
                    return;
                }
            }
        });
    }

    String socketPath() {
        return socket.toString();
    }

    List<String> requests() {
        return requests;
    }

    static String json(int status, String body) {
        return "HTTP/1.1 " + status + " X\r\nContent-Type: application/json\r\nContent-Length: " + body.length()
                + "\r\nConnection: close\r\n\r\n" + body;
    }

    static String noContent() {
        return "HTTP/1.1 204 No Content\r\nConnection: close\r\n\r\n";
    }

    static String chunked(String body) {
        return "HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\nConnection: close\r\n\r\n"
                + Integer.toHexString(body.length()) + "\r\n" + body + "\r\n0\r\n\r\n";
    }

    private static String readRequest(SocketChannel client) throws IOException {
        ByteArrayOutputStream all = new ByteArrayOutputStream();
        ByteBuffer buffer = ByteBuffer.allocate(1024);
        while (!all.toString(StandardCharsets.ISO_8859_1).contains("\r\n\r\n")) {
            if (client.read(buffer) == -1) {
                break;
            }
            all.write(buffer.array(), 0, buffer.position());
            buffer.clear();
        }
        return all.toString(StandardCharsets.ISO_8859_1);
    }

    @Override
    public void close() throws IOException {
        server.close();
        Files.deleteIfExists(socket);
        Files.deleteIfExists(dir);
    }
}
