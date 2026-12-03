package com.example.agent.ai;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class HostsBlocklistTest {
    @TempDir Path directory;

    @Test
    void updatesOnlyOwnedSectionAndCanRemoveIt() throws Exception {
        Path hosts = directory.resolve("hosts");
        Files.writeString(hosts, "127.0.0.1 localhost\n");
        HostsBlocklist.reconcile(hosts, List.of("chatgpt.com"));
        assertThat(Files.readString(hosts)).contains("127.0.0.1 localhost", "0.0.0.0 chatgpt.com");
        HostsBlocklist.reconcile(hosts, List.of());
        assertThat(Files.readString(hosts)).contains("127.0.0.1 localhost").doesNotContain("chatgpt.com");
    }

    @Test
    void refusesMalformedOwnedSection() throws Exception {
        Path hosts = directory.resolve("hosts");
        Files.writeString(hosts, "# BEGIN PCAgent AI BLOCKLIST\nkept content");
        assertThatThrownBy(() -> HostsBlocklist.reconcile(hosts, List.of())).isInstanceOf(java.io.IOException.class);
        assertThat(Files.readString(hosts)).contains("kept content");
    }
}
