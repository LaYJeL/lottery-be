package com.game.lottery.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.game.lottery.config.SmsProperties;
import com.game.lottery.exception.SmsDeliveryException;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** {@link TurboSmsService} against a local HTTP server that answers like the documented API. */
class TurboSmsServiceTest {

    private static final String PHONE = "+380501234567";
    private static final String TEXT = "LuckyPlay: ваш код 123456.";
    private static final String REQUEST_ID = "7d6a3b1e-0f0c-4a35-9d0e-5b5a3c1f2e11";
    private static final String ACCEPTED = """
            {"response_code":0,"response_status":"OK","response_result":[{"phone":"380501234567","response_code":0,
             "message_id":"f83f8868-5e46-c6cf-e4fb-615e5a293754","response_status":"OK"}]}""";
    private static final Duration READ_TIMEOUT = Duration.ofMillis(300);

    private final List<JsonNode> bodies = new CopyOnWriteArrayList<>();
    private final List<String> authorizations = new CopyOnWriteArrayList<>();
    private volatile int status = 200;
    private volatile String answer = ACCEPTED;
    private volatile int unansweredRequests;
    private volatile boolean stallInBody;
    private HttpServer server;
    private TurboSmsService service;

    @BeforeEach
    void setUp() throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.setExecutor(Executors.newCachedThreadPool());
        server.createContext("/message/send.json", exchange -> {
            authorizations.add(exchange.getRequestHeaders().getFirst("Authorization"));
            bodies.add(new ObjectMapper().readTree(exchange.getRequestBody()));
            if (bodies.size() <= unansweredRequests) {
                return; // never answered: the client runs into its read timeout
            }
            byte[] bytes = answer.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            if (stallInBody) {
                exchange.sendResponseHeaders(status, bytes.length);
                exchange.getResponseBody().write(bytes, 0, bytes.length / 2);
                exchange.getResponseBody().flush();
                return; // the rest never comes
            }
            exchange.sendResponseHeaders(status, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
        service = new TurboSmsService(properties("token-1", "LuckyPlay"));
    }

    @AfterEach
    void stopServer() {
        server.stop(0);
    }

    @Test
    void sendSms_shouldPostDocumentedRequest_whenProviderAccepts() {
        service.sendSms(PHONE, TEXT, REQUEST_ID);

        assertThat(authorizations).containsExactly("Bearer token-1");
        JsonNode body = bodies.get(0);
        assertThat(body.path("recipients").get(0).asText()).isEqualTo("380501234567");
        assertThat(body.path("sms").path("sender").asText()).isEqualTo("LuckyPlay");
        assertThat(body.path("sms").path("text").asText()).isEqualTo(TEXT);
        assertThat(body.path("sequence_id").asText()).isEqualTo(REQUEST_ID);
    }

    @Test
    void sendSms_shouldThrowWithProviderStatus_whenRecipientRejected() {
        answer = """
                {"response_code":802,"response_status":"SUCCESS_MESSAGE_PARTIAL_ACCEPTED","response_result":[{
                 "phone":"380501234567","response_code":404,"message_id":null,
                 "response_status":"NOT_ALLOWED_NUMBER_STOPLIST"}]}""";

        assertFailure("NOT_ALLOWED_NUMBER_STOPLIST");
    }

    @Test
    void sendSms_shouldThrowWithProviderStatus_whenWholeRequestRejected() {
        answer = "{\"response_code\":203,\"response_status\":\"REQUIRED_BALANCE\",\"response_result\":null}";

        assertFailure("REQUIRED_BALANCE");
        assertThat(bodies).hasSize(1);
    }

    @Test
    void sendSms_shouldThrow_whenHttpErrorOrUnreadableAnswer() {
        status = 500;
        answer = "{\"phone\":\"380501234567\"}";
        assertFailure("HTTP 500");
        status = 200;
        answer = "not json";
        assertFailure("Unreadable answer");
    }

    @Test
    void sendSms_shouldRepeatWithSameSequenceId_whenFirstRequestGetsNoAnswer() {
        unansweredRequests = 1;

        service.sendSms(PHONE, TEXT, REQUEST_ID);

        assertThat(bodies).hasSize(2);
        assertThat(bodies).allSatisfy(body -> assertThat(body.path("sequence_id").asText()).isEqualTo(REQUEST_ID));
    }

    @Test
    void sendSms_shouldGiveUpAfterSecondAttempt_whenProviderNeverAnswers() {
        unansweredRequests = Integer.MAX_VALUE;

        assertFailure("not reachable");
        assertThat(bodies).hasSize(2);
    }

    @Test
    @Timeout(value = 10, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void sendSms_shouldFail_whenAnswerStopsInTheMiddle() {
        stallInBody = true;

        assertFailure("stopped answering");
        assertThat(bodies).hasSize(2);
    }

    @Test
    void constructor_shouldFail_whenTokenOrSenderMissing() {
        assertThatThrownBy(() -> new TurboSmsService(properties(" ", "LuckyPlay")))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("TURBOSMS_TOKEN");
        assertThatThrownBy(() -> new TurboSmsService(properties("token-1", "")))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("TURBOSMS_SENDER");
    }

    private void assertFailure(String reason) {
        assertThatThrownBy(() -> service.sendSms(PHONE, TEXT, REQUEST_ID))
                .isInstanceOfSatisfying(SmsDeliveryException.class, ex -> {
                    assertThat(ex.getMessage()).contains(reason).doesNotContain("501234567").doesNotContain("123456");
                    assertThat(ex.getErrorCode()).isEqualTo("SMS_DELIVERY_FAILED");
                });
    }

    private SmsProperties properties(String token, String sender) {
        SmsProperties properties = new SmsProperties();
        properties.getTurbosms().setBaseUrl("http://127.0.0.1:" + server.getAddress().getPort());
        properties.getTurbosms().setToken(token);
        properties.getTurbosms().setSender(sender);
        properties.getTurbosms().setReadTimeout(READ_TIMEOUT);
        return properties;
    }
}
