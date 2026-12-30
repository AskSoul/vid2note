package com.vid2note.user;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

public class TailscaleSupportTest {

    private static final String STATUS_ONLINE = """
            {"Self":{"ID":"abc","DNSName":"my-pc.tail1234.ts.net.","Online":true},
             "Peer":{"x":{"DNSName":"other.tail1234.ts.net.","Online":true}}}
            """;

    private static final String STATUS_OFFLINE = """
            {"Self":{"ID":"abc","DNSName":"my-pc.tail1234.ts.net.","Online":false}}
            """;

    private static final String SERVE_OK = """
            {"TCP":{"443":{"HTTPS":true}},
             "Web":{"my-pc.tail1234.ts.net:443":{"Handlers":{"/":{"Proxy":"http://127.0.0.1:8801"}}}}}
            """;

    private static final String SERVE_WRONG_PORT = """
            {"TCP":{"443":{"HTTPS":true}},
             "Web":{"my-pc.tail1234.ts.net:443":{"Handlers":{"/":{"Proxy":"http://127.0.0.1:3000"}}}}}
            """;

    private static final String SERVE_NO_HTTPS = """
            {"TCP":{"80":{"HTTP":true}},
             "Web":{"my-pc.tail1234.ts.net:80":{"Handlers":{"/":{"Proxy":"http://127.0.0.1:8801"}}}}}
            """;

    @Test
    void parseOnlineDnsNameTrimsTrailingDot() {
        assertEquals("my-pc.tail1234.ts.net", TailscaleSupport.parseOnlineDnsName(STATUS_ONLINE));
    }

    @Test
    void parseOnlineDnsNameRejectsOfflineAndInvalid() {
        assertNull(TailscaleSupport.parseOnlineDnsName(STATUS_OFFLINE));
        assertNull(TailscaleSupport.parseOnlineDnsName(null));
        assertNull(TailscaleSupport.parseOnlineDnsName(""));
        assertNull(TailscaleSupport.parseOnlineDnsName("not-json"));
        assertNull(TailscaleSupport.parseOnlineDnsName("{\"Self\":{\"DNSName\":\"a b\",\"Online\":true}}"));
    }

    @Test
    void detectUrlWithServeJson() {
        assertEquals("https://my-pc.tail1234.ts.net", TailscaleSupport.detectUrl(STATUS_ONLINE, SERVE_OK, null));
    }

    @Test
    void detectUrlRejectsServeNotExposingHttpsOrWrongPort() {
        assertNull(TailscaleSupport.detectUrl(STATUS_ONLINE, SERVE_NO_HTTPS, null));
        assertNull(TailscaleSupport.detectUrl(STATUS_ONLINE, SERVE_WRONG_PORT, null));
        assertNull(TailscaleSupport.detectUrl(STATUS_ONLINE, "{}", ""));
        assertNull(TailscaleSupport.detectUrl(STATUS_ONLINE, "bad-json", null));
    }

    @Test
    void detectUrlFallsBackToServeText() {
        String text = """
                https://my-pc.tail1234.ts.net (tailnet only)
                |-- / proxy http://127.0.0.1:8801
                """;
        assertTrue(TailscaleSupport.serveTextExposesHttps(text));
        assertEquals("https://my-pc.tail1234.ts.net", TailscaleSupport.detectUrl(STATUS_ONLINE, null, text));
        assertFalse(TailscaleSupport.serveTextExposesHttps("No serve config"));
        assertNull(TailscaleSupport.detectUrl(STATUS_OFFLINE, SERVE_OK, text));
    }

    @Test
    void serveJsonRequiresHttpsAndLocalPort() {
        assertTrue(TailscaleSupport.serveJsonExposesHttps(SERVE_OK));
        assertFalse(TailscaleSupport.serveJsonExposesHttps(SERVE_NO_HTTPS));
        assertFalse(TailscaleSupport.serveJsonExposesHttps(SERVE_WRONG_PORT));
        assertFalse(TailscaleSupport.serveJsonExposesHttps(null));
    }
}
