package com.example.agent.exam;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ExamFirewallPlannerTest {

    @Test
    void blocksEverythingExceptAlwaysAllowedRangesWhenAllowlistIsEmpty() {
        var plan = ExamFirewallPlanner.plan(List.of());

        assertEquals(List.of("1.0.0.0-126.255.255.255", "128.0.0.0-169.253.255.255",
                "169.255.0.0-223.255.255.255", "240.0.0.0-255.255.255.254"), plan.ipv4BlockRanges());
        assertEquals(List.of("2000::-3fff:ffff:ffff:ffff:ffff:ffff:ffff:ffff"), plan.ipv6BlockRanges());
    }

    @Test
    void leavesHolesForServerDnsAndLocalSubnet() {
        var plan = ExamFirewallPlanner.plan(List.of("203.0.113.10", "8.8.8.8", "192.168.10.23/24", "bad-entry"));

        assertTrue(plan.ipv4BlockRanges().contains("1.0.0.0-8.8.8.7"));
        assertTrue(plan.ipv4BlockRanges().contains("8.8.8.9-126.255.255.255"));
        assertTrue(plan.ipv4BlockRanges().contains("169.255.0.0-192.168.9.255"));
        assertTrue(plan.ipv4BlockRanges().contains("192.168.11.0-203.0.113.9"));
        assertTrue(plan.ipv4BlockRanges().contains("203.0.113.11-223.255.255.255"));
        assertFalse(plan.isBlocked("192.168.10.200"));
        assertFalse(plan.isBlocked("203.0.113.10"));
        assertTrue(plan.isBlocked("1.1.1.1"));
        assertTrue(plan.isBlocked("203.0.113.11"));
    }

    @Test
    void excludesAllowedIpv6AddressesFromGlobalUnicastBlock() {
        var plan = ExamFirewallPlanner.plan(List.of("2001:db8::1", "fe80::1/64"));

        assertEquals(List.of("2000::-2001:db8::", "2001:db8::2-3fff:ffff:ffff:ffff:ffff:ffff:ffff:ffff"),
                plan.ipv6BlockRanges());
        assertFalse(plan.isBlocked("2001:db8::1"));
        assertTrue(plan.isBlocked("2606:4700::1111"));
    }

    @Test
    void signatureChangesOnlyWhenRangesChange() {
        var first = ExamFirewallPlanner.plan(List.of("10.0.0.5", "10.0.0.6"));
        var reordered = ExamFirewallPlanner.plan(List.of("10.0.0.6", "10.0.0.5", "10.0.0.5"));
        var different = ExamFirewallPlanner.plan(List.of("10.0.0.7"));

        assertEquals(first.signature(), reordered.signature());
        assertNotEquals(first.signature(), different.signature());
    }

    @Test
    void choosesAnExternalProbeOutsideTheAllowlist() {
        assertEquals("1.1.1.1", ExamFirewallPlanner.plan(List.of()).externalProbe().orElseThrow());
        assertEquals("8.8.8.8", ExamFirewallPlanner.plan(List.of("1.1.1.1")).externalProbe().orElseThrow());
    }
}
