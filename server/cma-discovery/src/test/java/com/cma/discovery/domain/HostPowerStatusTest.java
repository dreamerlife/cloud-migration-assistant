package com.cma.discovery.domain;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class HostPowerStatusTest {
    @Test
    void normalizesCloudSnapshotsWithoutGuessingMissingOrTransitionalStates() {
        assertEquals(HostPowerStatus.RUNNING, HostPowerStatus.fromCloud("Running"));
        assertEquals(HostPowerStatus.RUNNING, HostPowerStatus.fromCloud("ACTIVE"));
        assertEquals(HostPowerStatus.RUNNING, HostPowerStatus.fromCloud("active"));
        assertEquals(HostPowerStatus.STOPPED, HostPowerStatus.fromCloud(" Stopped "));
        assertEquals(HostPowerStatus.STOPPED, HostPowerStatus.fromCloud("SHUTOFF"));
        assertEquals(HostPowerStatus.STARTING, HostPowerStatus.fromCloud("STARTING"));
        assertEquals(HostPowerStatus.STOPPING, HostPowerStatus.fromCloud("Stopping"));
        assertEquals(HostPowerStatus.RESTARTING, HostPowerStatus.fromCloud("HARD_REBOOT"));
        assertEquals(HostPowerStatus.CREATING, HostPowerStatus.fromCloud("PENDING"));
        assertEquals(HostPowerStatus.ERROR, HostPowerStatus.fromCloud("LAUNCH_FAILED"));
        assertEquals(HostPowerStatus.UNKNOWN, HostPowerStatus.fromCloud("SHUTDOWN"));
        assertEquals(HostPowerStatus.UNKNOWN, HostPowerStatus.fromCloud("new_state"));
        assertEquals(HostPowerStatus.NONE, HostPowerStatus.fromCloud(null));
        assertEquals(HostPowerStatus.NONE, HostPowerStatus.fromCloud("  "));
    }
}
