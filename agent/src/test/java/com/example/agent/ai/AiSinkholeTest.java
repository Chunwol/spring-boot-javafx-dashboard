package com.example.agent.ai;

import org.junit.jupiter.api.Test;

import javax.net.ssl.SNIHostName;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;
import java.io.IOException;
import java.net.InetAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AiSinkholeTest {
    private final LinkedBlockingQueue<String> hosts = new LinkedBlockingQueue<>();

    @Test
    void reportsTheServerNameOfARealTlsClientHello() throws Exception {
        try (AiSinkhole sinkhole = new AiSinkhole(new int[]{0}, (host, clientPort, serverPort) -> hosts.add(host))) {
            assertTrue(sinkhole.start());
            try (SSLSocket client = (SSLSocket) SSLSocketFactory.getDefault()
                    .createSocket(InetAddress.getByName(AiSinkhole.ADDRESS), sinkhole.ports()[0])) {
                var parameters = client.getSSLParameters();
                parameters.setServerNames(List.of(new SNIHostName("chatgpt.com")));
                client.setSSLParameters(parameters);
                client.setSoTimeout(3_000);
                try { client.startHandshake(); } catch (IOException expectedBecauseSinkholeCloses) { }
            }
            assertEquals("chatgpt.com", hosts.poll(3, TimeUnit.SECONDS));
        }
    }

    @Test
    void reportsTheHostHeaderOfPlainHttp() throws Exception {
        try (AiSinkhole sinkhole = new AiSinkhole(new int[]{0}, (host, clientPort, serverPort) -> hosts.add(host))) {
            assertTrue(sinkhole.start());
            try (Socket client = new Socket(AiSinkhole.ADDRESS, sinkhole.ports()[0])) {
                client.getOutputStream().write("GET / HTTP/1.1\r\nHost: Claude.ai:80\r\n\r\n".getBytes(StandardCharsets.US_ASCII));
                client.getOutputStream().flush();
                assertEquals("claude.ai", hosts.poll(3, TimeUnit.SECONDS));
            }
        }
    }

    @Test
    void ignoresBytesThatNameNoHost() throws Exception {
        try (AiSinkhole sinkhole = new AiSinkhole(new int[]{0}, (host, clientPort, serverPort) -> hosts.add(host))) {
            assertTrue(sinkhole.start());
            try (Socket client = new Socket(AiSinkhole.ADDRESS, sinkhole.ports()[0])) {
                client.getOutputStream().write(new byte[]{0x16, 0x03, 0x01, 0x00, 0x02, 0x01, 0x00});
                client.shutdownOutput();
            }
            assertNull(hosts.poll(500, TimeUnit.MILLISECONDS));
        }
    }

    @Test
    void hostsSectionPointsDomainsAndTheirWwwNamesAtTheSinkhole() throws Exception {
        Path file = Files.createTempFile("hosts", "");
        Files.writeString(file, "127.0.0.1 localhost\n");
        try {
            HostsBlocklist.reconcile(file, List.of("chatgpt.com", "www.claude.ai"), AiSinkhole.ADDRESS);
            String hostsText = Files.readString(file);
            assertTrue(hostsText.contains("127.0.0.77 chatgpt.com"));
            assertTrue(hostsText.contains("127.0.0.77 www.chatgpt.com"));
            assertTrue(hostsText.contains(":: www.chatgpt.com"));
            assertTrue(hostsText.contains("127.0.0.77 www.claude.ai"));
            assertTrue(!hostsText.contains("www.www.claude.ai"));
            assertTrue(hostsText.contains("127.0.0.1 localhost"));
        } finally { Files.deleteIfExists(file); }
    }
}
