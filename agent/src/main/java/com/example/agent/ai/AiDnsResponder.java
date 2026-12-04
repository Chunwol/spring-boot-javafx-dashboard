package com.example.agent.ai;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.ByteBuffer;
import java.util.Arrays;

/**
 * NRPT가 보낸 차단 도메인 조회에만 답한다. A 조회에는 싱크홀 주소를, 나머지에는 빈 응답을 준다.
 */
final class AiDnsResponder implements AutoCloseable {
    private static final int HEADER = 12;
    private final int requestedPort;
    private DatagramSocket socket;

    AiDnsResponder(int port) {
        this.requestedPort = port;
    }

    synchronized boolean start() {
        if (socket != null) return true;
        try {
            DatagramSocket opened = new DatagramSocket(
                    new InetSocketAddress(InetAddress.getByName(AiSinkhole.ADDRESS), requestedPort));
            socket = opened;
            Thread thread = new Thread(() -> serve(opened), "ai-dns-responder");
            thread.setDaemon(true);
            thread.start();
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    synchronized int port() {
        return socket == null ? -1 : socket.getLocalPort();
    }

    @Override
    public synchronized void close() {
        if (socket != null) socket.close();
        socket = null;
    }

    private static void serve(DatagramSocket socket) {
        byte[] buffer = new byte[1500];
        while (!socket.isClosed()) {
            try {
                DatagramPacket request = new DatagramPacket(buffer, buffer.length);
                socket.receive(request);
                byte[] response = reply(Arrays.copyOf(buffer, request.getLength()));
                if (response != null) socket.send(new DatagramPacket(response, response.length, request.getSocketAddress()));
            } catch (Exception ignored) {
                // 깨진 요청은 버린다. 소켓이 닫히면 반복이 끝난다.
            }
        }
    }

    private static byte[] reply(byte[] query) throws IOException {
        if (query.length < HEADER || (query[2] & 0x80) != 0 || query[4] != 0 || query[5] != 1) return null;
        int end = HEADER;
        while (end < query.length && query[end] != 0) end += (query[end] & 0xff) + 1;
        end += 5; // 이름 끝의 0, QTYPE, QCLASS
        if (end > query.length) return null;
        boolean a = query[end - 4] == 0 && query[end - 3] == 1;
        ByteBuffer response = ByteBuffer.allocate(end + (a ? 16 : 0));
        response.put(query, 0, 2).putShort((short) (0x8480 | ((query[2] & 0x01) << 8)));
        response.putShort((short) 1).putShort((short) (a ? 1 : 0)).putShort((short) 0).putShort((short) 0);
        response.put(query, HEADER, end - HEADER);
        if (a) {
            // 이름은 질문을 가리키는 포인터, TTL은 해제 후 바로 반영되도록 5초
            response.putShort((short) 0xC00C).putShort((short) 1).putShort((short) 1).putInt(5)
                    .putShort((short) 4).put(InetAddress.getByName(AiSinkhole.ADDRESS).getAddress());
        }
        return response.array();
    }
}
