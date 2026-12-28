package com.cma.discovery.domain;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AgentOsSupportTest {

    @Test
    void rejectsPrd322UnsupportedSystems() {
        assertFalse(AgentOsSupport.check("CentOS", "6.10", "x86_64").supported());
        assertFalse(AgentOsSupport.check("CentOS Linux 6", "", "x86_64").supported());
        assertFalse(AgentOsSupport.check("Red Hat Enterprise Linux", "6.9", "x86_64").supported());
        assertFalse(AgentOsSupport.check("RHEL", "6.5", "x86_64").supported());
        assertFalse(AgentOsSupport.check("Windows Server 2008 R2", "6.1", "x86_64").supported());
        assertFalse(AgentOsSupport.check("Windows Server", "2008", "x86_64").supported());
        assertFalse(AgentOsSupport.check("Windows Server 2012", "6.2.9200", "x86_64").supported());
        assertFalse(AgentOsSupport.check("Windows Server 2019", "10.0", "32 位").supported());
        assertFalse(AgentOsSupport.check("Ubuntu", "22.04", "i686").supported());
        assertFalse(AgentOsSupport.check("Debian", "11", "x86").supported());
    }

    @Test
    void acceptsSupportedSystems() {
        assertTrue(AgentOsSupport.check("CentOS", "7.9", "x86_64").supported());
        assertTrue(AgentOsSupport.check("RHEL", "8.8", "x86_64").supported());
        assertTrue(AgentOsSupport.check("Ubuntu", "22.04", "arm64").supported());
        assertTrue(AgentOsSupport.check("Windows Server 2012 R2", "6.3", "x86_64").supported());
        assertTrue(AgentOsSupport.check("Windows Server 2022", "10.0", "x86_64").supported());
        assertTrue(AgentOsSupport.check(null, null, null).supported());
    }
}
