package com.example.agent.exam;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;

class UsbBlockManagerTest {

    private final ObjectMapper mapper = new ObjectMapper();

    private ObjectNode policy(boolean enabled) {
        return mapper.createObjectNode().put("enabled", enabled);
    }

    private ObjectNode statusNode(boolean snapshot, boolean policyPresent, boolean serviceBlocked,
                                  int disabledDevices, boolean verificationOk) {
        ObjectNode root = mapper.createObjectNode();
        root.put("snapshot", snapshot);
        root.put("policyPresent", policyPresent);
        root.put("serviceBlocked", serviceBlocked);
        root.put("disabledDevices", disabledDevices);
        ObjectNode ver = mapper.createObjectNode();
        ver.put("ok", verificationOk);
        ver.put("detail", verificationOk ? "" : "POLICY_MISSING");
        root.set("verification", ver);
        return root;
    }

    @Test
    void appliesWhenEnabledAndReleasesWhenDisabled() throws Exception {
        List<String> actions = new ArrayList<>();
        AtomicBoolean active = new AtomicBoolean(false);
        AtomicLong clock = new AtomicLong(1_000L);
        UsbBlockManager manager = new UsbBlockManager(mapper, (action, input) -> {
            actions.add(action);
            return switch (action) {
                case "Status" -> statusNode(active.get(), active.get(), active.get(), active.get() ? 1 : 0, active.get());
                case "Apply" -> {
                    active.set(true);
                    yield mapper.createObjectNode().put("state", "ACTIVE").put("detail", "");
                }
                case "Release" -> {
                    active.set(false);
                    yield mapper.createObjectNode().put("state", "OFF").put("detail", "");
                }
                default -> throw new IllegalArgumentException(action);
            };
        }, clock::get, true, Runnable::run);

        manager.onHeartbeatPolicy(policy(true));
        assertThat(manager.state()).isEqualTo("ACTIVE");
        assertThat(actions).containsExactly("Status", "Apply");

        manager.onHeartbeatPolicy(policy(false));
        assertThat(manager.state()).isEqualTo("OFF");
        assertThat(actions).containsExactly("Status", "Apply", "Status", "Release");

        // Once OFF and leftoverChecked, subsequent reconciles do not invoke PowerShell
        actions.clear();
        manager.reconcile();
        assertThat(actions).isEmpty();
    }

    @Test
    void reconvergesImmediatelyWhenPolicyFlipsMidApply() throws Exception {
        List<String> actions = new ArrayList<>();
        AtomicBoolean active = new AtomicBoolean(false);
        AtomicLong clock = new AtomicLong(1_000L);
        final UsbBlockManager[] holder = new UsbBlockManager[1];
        AtomicBoolean flipped = new AtomicBoolean(false);

        UsbBlockManager manager = new UsbBlockManager(mapper, (action, input) -> {
            actions.add(action);
            return switch (action) {
                case "Status" -> statusNode(active.get(), active.get(), active.get(), 0, active.get());
                case "Apply" -> {
                    active.set(true);
                    // Simulate an OFF heartbeat arriving while Apply is still executing
                    if (flipped.compareAndSet(false, true)) {
                        holder[0].onHeartbeatPolicy(policy(false));
                    }
                    yield mapper.createObjectNode().put("state", "ACTIVE").put("detail", "");
                }
                case "Release" -> {
                    active.set(false);
                    yield mapper.createObjectNode().put("state", "OFF").put("detail", "");
                }
                default -> throw new IllegalArgumentException(action);
            };
        }, clock::get, true, task -> {
            // Defer recursive trigger during mid-flight to prove reconcile's own loop handles convergence
            if (!flipped.get()) task.run();
        });
        holder[0] = manager;

        manager.onHeartbeatPolicy(policy(true));
        assertThat(manager.state()).isEqualTo("OFF");
        assertThat(actions).containsExactly("Status", "Apply", "Status", "Release");
    }

    @Test
    void cleansUpLeftoverRegistryEvenWithoutSnapshotWhenServerPolicyIsOff() throws Exception {
        List<String> actions = new ArrayList<>();
        AtomicLong clock = new AtomicLong(1_000L);
        UsbBlockManager manager = new UsbBlockManager(mapper, (action, input) -> {
            actions.add(action);
            return switch (action) {
                // Snapshot missing, but USBSTOR Start=4 and policy key remain (e.g. operator mode / contaminated BASELINE)
                case "Status" -> statusNode(false, true, true, 0, false);
                case "Release" -> mapper.createObjectNode().put("state", "OFF").put("detail", "");
                default -> throw new IllegalArgumentException(action);
            };
        }, clock::get, true, Runnable::run);

        manager.onHeartbeatPolicy(policy(false));
        assertThat(manager.state()).isEqualTo("OFF");
        assertThat(actions).containsExactly("Status", "Release");
    }

    @Test
    void watchdogReleasesAfterTenMinutesWithoutHeartbeat() throws Exception {
        List<String> actions = new ArrayList<>();
        AtomicBoolean active = new AtomicBoolean(true);
        AtomicLong clock = new AtomicLong(0L);
        UsbBlockManager manager = new UsbBlockManager(mapper, (action, input) -> {
            actions.add(action);
            return switch (action) {
                case "Status" -> statusNode(active.get(), active.get(), active.get(), 0, active.get());
                case "Apply" -> {
                    active.set(true);
                    yield mapper.createObjectNode().put("state", "ACTIVE").put("detail", "");
                }
                case "Release" -> {
                    active.set(false);
                    yield mapper.createObjectNode().put("state", "OFF").put("detail", "");
                }
                default -> throw new IllegalArgumentException(action);
            };
        }, clock::get, true, Runnable::run);

        manager.onHeartbeatPolicy(policy(true));
        assertThat(manager.state()).isEqualTo("ACTIVE");

        // Advance past 10-minute watchdog
        clock.addAndGet(TimeUnit.MINUTES.toNanos(11));
        manager.reconcile();
        assertThat(manager.state()).isEqualTo("RELEASED_BY_WATCHDOG");
        assertThat(actions).contains("Release");
    }
}
