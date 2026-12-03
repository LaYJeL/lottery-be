package com.game.lottery.integration;

import com.game.lottery.TestcontainersConfiguration;
import com.game.lottery.security.ratelimit.PostbackSourceAllowlist;
import com.game.lottery.service.postback.HmacUtils;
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
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.net.URI;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Spec 4.3 / 12.3: a client cannot spoof its IP with {@code X-Forwarded-For}, neither with the default configuration
 * (strategy {@code none}) nor with {@code native} + an explicit internal-proxy regex that does not match the TCP peer.
 * Real HTTP on a random port (MockMvc would bypass Tomcat's RemoteIpValve).
 * <p>
 * Each scenario sends a correctly signed BitLabs postback (403 {@code REJECTED_IP}, spec 12.3) and also asks a
 * test-only probe what the postback flow sees: {@code request.getRemoteAddr()} and the source allowlist decision.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import({ TestcontainersConfiguration.class, ForwardedHeaderSpoofIT.ClientIpProbe.class })
@TestPropertySource(properties = {
        "app.conversions.release-cron=-",
        "app.conversions.rematch-cron=-",
        "app.idempotency.cleanup-cron=-",
        "app.ledger.integrity-check-cron=-",
        "app.phone-verification.cleanup-cron=-",
        "app.networks.secrets.bitlabs=" + ForwardedHeaderSpoofIT.BITLABS_SECRET,
        "app.networks.public-base-url=http://localhost"
})
class ForwardedHeaderSpoofIT {

    static final String BITLABS_SECRET = "spoof-test-secret";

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
        @Autowired
        private JdbcTemplate jdbcTemplate;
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

        @Test
        void signedPostback_shouldBeRejectedIp_whenXForwardedForIsSpoofed() {
            String tx = "spoof" + UUID.randomUUID().toString().replace("-", "");
            String query = "uid=" + "A".repeat(22) + "&tx=" + tx + "&type=COMPLETE&usd=1.00";
            String hash = HmacUtils.hmacHex(HmacUtils.HMAC_SHA1, BITLABS_SECRET,
                    "http://localhost/api/public/postback/bitlabs?" + query);
            HttpHeaders headers = new HttpHeaders();
            headers.set("X-Forwarded-For", ALLOWLISTED_IP);
            headers.set("X-Real-IP", ALLOWLISTED_IP);
            headers.set("Forwarded", "for=" + ALLOWLISTED_IP);

            ResponseEntity<String> response = restTemplate.exchange(URI.create("http://127.0.0.1:" + port
                    + "/api/public/postback/bitlabs?" + query + "&hash=" + hash), HttpMethod.GET,
                    new HttpEntity<>(headers), String.class);

            assertThat(response.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
            assertThat(response.getBody()).isEqualTo("FORBIDDEN");
            Map<String, Object> row = jdbcTemplate.queryForMap("SELECT processing_status, signature_valid, remote_ip"
                    + " FROM lottery.postback_events WHERE raw_query LIKE ?", "%tx=" + tx + "%");
            assertThat(row).containsEntry("processing_status", "REJECTED_IP").containsEntry("signature_valid", true)
                    .containsEntry("remote_ip", "127.0.0.1");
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
