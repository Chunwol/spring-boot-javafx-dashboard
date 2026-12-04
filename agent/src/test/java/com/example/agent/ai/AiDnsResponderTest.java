package com.example.agent.ai;

import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AiDnsResponderTest {
    private static byte[] query(String name, int type) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.writeBytes(new byte[]{0x12, 0x34, 0x01, 0x00, 0, 1, 0, 0, 0, 0, 0, 0});
        for (String label : name.split("[.]")) {
            out.write(label.length());
            out.writeBytes(label.getBytes());
        }
        out.writeBytes(new byte[]{0, 0, (byte) type, 0, 1});
        return out.toByteArray();
    }

    private static byte[] ask(int port, byte[] request) throws Exception {
        try (DatagramSocket socket = new DatagramSocket()) {
            socket.setSoTimeout(3_000);
            socket.send(new DatagramPacket(request, request.length, InetAddress.getByName("127.0.0.77"), port));
            DatagramPacket response = new DatagramPacket(new byte[512], 512);
            socket.receive(response);
            return Arrays.copyOf(response.getData(), response.getLength());
        }
    }

    @Test
    void sendsEveryBlockedNameToTheSinkholeAndGivesNoOtherRecords() throws Exception {
        try (AiDnsResponder responder = new AiDnsResponder(0)) {
            assertTrue(responder.start());

            byte[] a = ask(responder.port(), query("api.openai.com", 1));
            assertEquals(0x12, a[0]);
            assertEquals(0x34, a[1]);
            assertTrue((a[2] & 0x80) != 0, "response bit");
            assertEquals(0, a[3] & 0x0f, "NOERROR");
            assertEquals(1, a[7], "one answer");
            assertArrayEquals(new byte[]{127, 0, 0, 77}, Arrays.copyOfRange(a, a.length - 4, a.length));

            byte[] aaaa = ask(responder.port(), query("api.openai.com", 28));
            assertEquals(0, aaaa[3] & 0x0f);
            assertEquals(0, aaaa[7], "no IPv6 answer, so clients fall back to IPv4");
        }
    }
}
