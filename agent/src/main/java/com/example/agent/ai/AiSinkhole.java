package com.example.agent.ai;

import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/**
 * 차단 도메인을 hosts 파일로 이 루프백 주소에 보내고, 접속을 시도하면 TLS SNI 또는 HTTP Host로 도메인을 알아낸다.
 * 브라우저는 실패한 접속을 방문 기록에 남기지 않으므로 차단된 접속 시도는 여기서만 알 수 있다.
 * 응답은 보내지 않고 바로 닫아 접속은 계속 실패한다.
 */
final class AiSinkhole implements AutoCloseable {
    static final String ADDRESS = "127.0.0.77";
    private static final int MAX_BYTES = 32 * 1024;

    interface Listener {
        /** 연결이 아직 열려 있을 때 호출되므로 clientPort로 접속한 프로세스를 찾을 수 있다. */
        void onAttempt(String host, int clientPort, int serverPort);
    }

    private final int[] requestedPorts;
    private final Listener listener;
    private final List<ServerSocket> servers = new ArrayList<>();
    private ThreadPoolExecutor workers;

    AiSinkhole(int[] ports, Listener listener) {
        this.requestedPorts = ports.clone();
        this.listener = listener;
    }

    /** 모든 포트를 열었을 때만 true. 실패하면 아무것도 열어 두지 않는다. */
    synchronized boolean start() {
        if (!servers.isEmpty()) return true;
        try {
            workers = new ThreadPoolExecutor(2, 8, 30, TimeUnit.SECONDS, new ArrayBlockingQueue<>(64),
                    runnable -> daemon(runnable, "ai-sinkhole-worker"), new ThreadPoolExecutor.DiscardPolicy());
            for (int port : requestedPorts) {
                ServerSocket server = new ServerSocket();
                servers.add(server);
                server.bind(new InetSocketAddress(InetAddress.getByName(ADDRESS), port));
                daemon(() -> accept(server), "ai-sinkhole-" + port).start();
            }
            return true;
        } catch (IOException e) {
            close();
            return false;
        }
    }

    synchronized int[] ports() {
        return servers.stream().mapToInt(ServerSocket::getLocalPort).toArray();
    }

    @Override
    public synchronized void close() {
        for (ServerSocket server : servers) {
            try { server.close(); } catch (IOException ignored) { }
        }
        servers.clear();
        if (workers != null) workers.shutdownNow();
    }

    private void accept(ServerSocket server) {
        ThreadPoolExecutor pool = workers;
        while (!server.isClosed()) {
            try {
                Socket client = server.accept();
                pool.execute(() -> handle(client, server.getLocalPort()));
            } catch (IOException e) {
                if (server.isClosed()) return;
            }
        }
    }

    private void handle(Socket client, int serverPort) {
        try (client) {
            client.setSoTimeout(3_000);
            Optional<String> host = readHost(client.getInputStream());
            if (host.isPresent()) listener.onAttempt(host.get(), client.getPort(), serverPort);
        } catch (Exception ignored) {
            // 깨진 요청은 버린다. 연결은 어차피 닫힌다.
        }
    }

    private static Optional<String> readHost(InputStream input) throws IOException {
        DataInputStream data = new DataInputStream(input);
        int first = data.read();
        if (first < 0) return Optional.empty();
        if (first != 0x16) return httpHost(first, data);
        data.readUnsignedShort();
        int length = data.readUnsignedShort();
        if (length > MAX_BYTES) return Optional.empty();
        byte[] record = new byte[length];
        data.readFully(record);
        return serverName(ByteBuffer.wrap(record));
    }

    /** ClientHello의 server_name 확장. 길이가 맞지 않으면 예외가 나고 상위에서 버린다. */
    private static Optional<String> serverName(ByteBuffer hello) {
        if (hello.get() != 1) return Optional.empty();
        skip(hello, 3 + 2 + 32);
        skip(hello, hello.get() & 0xff);
        skip(hello, hello.getShort() & 0xffff);
        skip(hello, hello.get() & 0xff);
        int extensionsEnd = (hello.getShort() & 0xffff) + hello.position();
        while (hello.position() + 4 <= Math.min(extensionsEnd, hello.limit())) {
            int type = hello.getShort() & 0xffff;
            int size = hello.getShort() & 0xffff;
            if (type != 0) {
                skip(hello, size);
                continue;
            }
            skip(hello, 2 + 1);
            byte[] name = new byte[hello.getShort() & 0xffff];
            hello.get(name);
            return normalize(new String(name, StandardCharsets.US_ASCII));
        }
        return Optional.empty();
    }

    private static void skip(ByteBuffer buffer, int count) {
        buffer.position(buffer.position() + count);
    }

    private static Optional<String> httpHost(int first, InputStream input) throws IOException {
        StringBuilder request = new StringBuilder().append((char) first);
        int next;
        while (request.length() < MAX_BYTES && (next = input.read()) >= 0) {
            request.append((char) next);
            if (next == '\n' && request.toString().endsWith("\r\n\r\n")) break;
        }
        for (String line : request.toString().split("\r\n")) {
            if (line.regionMatches(true, 0, "Host:", 0, 5)) {
                return normalize(line.substring(5).trim().replaceFirst(":\\d+$", ""));
            }
        }
        return Optional.empty();
    }

    private static Optional<String> normalize(String host) {
        String value = host.toLowerCase(Locale.ROOT);
        return value.matches("[a-z0-9.-]{1,253}") ? Optional.of(value) : Optional.empty();
    }

    private static Thread daemon(Runnable runnable, String name) {
        Thread thread = new Thread(runnable, name);
        thread.setDaemon(true);
        return thread;
    }
}
