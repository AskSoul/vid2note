package com.vid2note.user;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

public class LanStatusSupportTest {

    @Test
    void privateIpv4Whitelist() {
        assertTrue(LanStatusSupport.isPrivateIpv4("10.52.230.141"));
        assertTrue(LanStatusSupport.isPrivateIpv4("192.168.1.20"));
        assertTrue(LanStatusSupport.isPrivateIpv4("172.16.0.5"));
        assertTrue(LanStatusSupport.isPrivateIpv4("172.31.255.254"));
        assertFalse(LanStatusSupport.isPrivateIpv4("172.32.0.1"));
        assertFalse(LanStatusSupport.isPrivateIpv4("8.8.8.8"));
        assertFalse(LanStatusSupport.isPrivateIpv4("localhost"));
        assertFalse(LanStatusSupport.isPrivateIpv4("10.0.0.256"));
        assertFalse(LanStatusSupport.isPrivateIpv4(""));
        assertFalse(LanStatusSupport.isPrivateIpv4(null));
    }

    @Test
    void certCoversIpRejectsMissingCertificate() {
        assertFalse(LanStatusSupport.certCoversIp(null, "10.0.0.1"));
    }

    @Test
    void invalidIpReturnsUnreachableWithoutProbe() {
        LanStatusService svc = new LanStatusService();
        LanStatusService.LanStatusVO vo = svc.status("not-an-ip");
        assertEquals("INVALID_IP", vo.message());
        assertFalse(vo.reachable());
        assertFalse(vo.certMatchesIp());
    }
}
