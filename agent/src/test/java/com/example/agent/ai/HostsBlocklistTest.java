package com.example.agent.ai;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class HostsBlocklistTest {
    @TempDir Path directory;

    private Path hosts(String content) throws Exception {
        Path hosts = directory.resolve("hosts");
        Files.writeString(hosts, content);
        Files.setLastModifiedTime(hosts, FileTime.fromMillis(1_000));
        return hosts;
    }

    @Test
    void neverWritesWhenThereIsNothingOfOursLeftBlocking() throws Exception {
        for (String content : new String[]{"127.0.0.1 localhost\n",
                "127.0.0.1 localhost\n# BEGIN PCAgent AI BLOCKLIST\n# END PCAgent AI BLOCKLIST\n"}) {
            Path hosts = hosts(content);
            HostsBlocklist.removeLeftover(hosts);
            assertThat(Files.getLastModifiedTime(hosts).toMillis()).isEqualTo(1_000);
            assertThat(Files.readString(hosts)).isEqualTo(content);
        }
    }

    @Test
    void removesBlockingLinesLeftByAnOlderAgent() throws Exception {
        Path hosts = hosts("127.0.0.1 localhost\n# BEGIN PCAgent AI BLOCKLIST\n127.0.0.77 chatgpt.com\n"
                + "# END PCAgent AI BLOCKLIST\n10.0.0.1 school\n");
        HostsBlocklist.removeLeftover(hosts);
        assertThat(Files.readString(hosts)).contains("127.0.0.1 localhost", "10.0.0.1 school")
                .doesNotContain("chatgpt.com", "PCAgent");
    }

    @Test
    void refusesMalformedOwnedSection() throws Exception {
        Path hosts = hosts("# BEGIN PCAgent AI BLOCKLIST\nkept content");
        assertThatThrownBy(() -> HostsBlocklist.removeLeftover(hosts)).isInstanceOf(java.io.IOException.class);
        assertThat(Files.readString(hosts)).contains("kept content");
    }
}
