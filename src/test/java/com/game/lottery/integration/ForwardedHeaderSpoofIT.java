package com.game.lottery.integration;

import com.game.lottery.TestcontainersConfiguration;
import com.game.lottery.security.ratelimit.PostbackSourceAllowlist;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.TestPropertySource;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Spec 4.3 / 12.3: a client cannot spoof its IP with {@code X-Forwarded-For}, neither with the default configuration
 * (strategy {@code none}) nor with {@code native} + an explicit internal-proxy regex that does not match the TCP peer.
 * Real HTTP on a random port (MockMvc would bypass Tomcat's RemoteIpValve).
 * <p>
 * BE-1 has no postback endpoint yet, so the request goes to a test-only probe that reports what the postback flow
 * will use: {@code request.getRemoteAddr()} and the source allowlist decision for it.
 * TODO(BE-2): send a correctly signed BitLabs postback instead and assert 403 {@code REJECTED_IP} (spec 12.3).
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import({ TestcontainersConfiguration.class, ForwardedHeaderSpoofIT.ClientIpProbe.class })
@TestPropertySource(properties = {
        "app.conversions.release-cron=-",
        "app.conversions.rematch-cron=-",
        "app.idempotency.cleanup-cron=-",
        "app.ledger.integrity-check-cron=-",
        "app.phone-verification.cleanup-cron=-"
})
class ForwardedHeaderSpoofIT {

    /** On the BitLabs allowlist seeded by migration 027. */
    static final String ALLOWLISTED_IP = "18.199.243.90";
    static final String PROBE_PATH = "/api/public/test-probe/client-ip";

    @Nested
    class DefaultConfiguration extends SpoofScenario {
    }

    @Nested
    @TestPropertySource(properties = {
            "server.forward-headers-strategy=native",
            "server.tomcat.remoteip.internal-proxies=10\\.9\\.9\\.9"
    })
    class NativeStrategyWithExplicitProxy extends SpoofScenario {
    }

    /**
     * Control: when the TCP peer <em>is</em> a configured proxy, Tomcat does take the client IP from
     * {@code X-Forwarded-For}. Proves the two scenarios above would detect a spoofable setup.
     */
    @Nested
    @TestPropertySource(properties = {
            "server.forward-headers-strategy=native",
            "server.tomcat.remoteip.internal-proxies=127\\.0\\.0\\.1"
    })
    class ControlTrustedLoopbackProxy {

        @Autowired
        private TestRestTemplate restTemplate;
        @LocalServerPort
        private int port;

        @Test
        void request_shouldUseForwardedClientIp_whenPeerIsTrustedProxy() {
            HttpHeaders headers = new HttpHeaders();
            headers.set("X-Forwarded-For", ALLOWLISTED_IP);

            ResponseEntity<Map<String, Object>> response = restTemplate.exchange(
                    "http://127.0.0.1:" + port + PROBE_PATH, HttpMethod.GET, new HttpEntity<>(headers),
                    new ParameterizedTypeReference<>() {
                    });

            assertThat(response.getBody()).containsEntry("remoteAddr", ALLOWLISTED_IP)
                    .containsEntry("allowlisted", true);
        }
    }

    abstract static class SpoofScenario {

        @Autowired
        private TestRestTemplate restTemplate;
        @Autowired
        private PostbackSourceAllowlist allowlist;
        @LocalServerPort
        private int port;

        @Test
        void request_shouldKeepTcpPeerAsClientIp_whenXForwardedForIsSpoofed() {
            assertThat(allowlist.isAllowlisted(ALLOWLISTED_IP)).as("027 seeds the BitLabs allowlist").isTrue();
            HttpHeaders headers = new HttpHeaders();
            headers.set("X-Forwarded-For", ALLOWLISTED_IP);
            headers.set("X-Real-IP", ALLOWLISTED_IP);
            headers.set("Forwarded", "for=" + ALLOWLISTED_IP);

            ResponseEntity<Map<String, Object>> response = restTemplate.exchange(
                    "http://127.0.0.1:" + port + PROBE_PATH, HttpMethod.GET,
                    new HttpEntity<>(headers), new ParameterizedTypeReference<>() {
                    });

            assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
            assertThat(response.getBody()).containsEntry("remoteAddr", "127.0.0.1")
                    .containsEntry("allowlisted", false);
        }
    }

    /** Test-only endpoint under the public path; not component-scanned (nested in a test class), imported above. */
    @RestController
    static class ClientIpProbe {

        private final PostbackSourceAllowlist allowlist;

        ClientIpProbe(PostbackSourceAllowlist allowlist) {
            this.allowlist = allowlist;
        }

        @GetMapping(PROBE_PATH)
        Map<String, Object> clientIp(HttpServletRequest request) {
            return Map.of("remoteAddr", request.getRemoteAddr(),
                    "allowlisted", allowlist.isAllowlisted(request.getRemoteAddr()));
        }
    }
}
