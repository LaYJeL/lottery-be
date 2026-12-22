package com.game.lottery.service;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.JsonNode;
import com.game.lottery.config.SmsProperties;
import com.game.lottery.exception.SmsDeliveryException;
import com.game.lottery.util.PhoneNumbers;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import java.io.IOException;
import java.util.List;

/**
 * Sends SMS through TurboSMS (https://turbosms.ua/en/api.html, {@code message/send}). The API answers HTTP 200 also for
 * failures; a message is accepted when its recipient entry has a {@code message_id}.
 * <p>
 * A request that got no complete answer is repeated once. {@code sequence_id} makes that safe: TurboSMS does not
 * execute the same id twice within 30 days and returns the first result instead. Never logs the text or an unmasked
 * phone number.
 */
@Slf4j
@Service
@ConditionalOnProperty(name = SmsProperties.PROVIDER, havingValue = SmsProperties.TURBOSMS)
public class TurboSmsService implements SmsService {

    private static final String SEND_PATH = "/message/send.json";
    private static final int MAX_ATTEMPTS = 2;

    private final RestClient restClient;
    private final String sender;

    public TurboSmsService(SmsProperties properties) {
        SmsProperties.Turbosms config = properties.getTurbosms();
        if (!StringUtils.hasText(config.getToken()) || !StringUtils.hasText(config.getSender())) {
            throw new IllegalStateException(SmsProperties.PROVIDER + "=turbosms requires app.sms.turbosms.token "
                    + "(TURBOSMS_TOKEN) and app.sms.turbosms.sender (TURBOSMS_SENDER)");
        }
        // Not the JDK HttpClient factory: its read timeout ends with the response headers, so a stalled body hangs
        SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory();
        requestFactory.setConnectTimeout(config.getConnectTimeout());
        requestFactory.setReadTimeout(config.getReadTimeout());
        this.restClient = RestClient.builder()
                .requestFactory(requestFactory)
                .baseUrl(config.getBaseUrl())
                .defaultHeaders(headers -> headers.setBearerAuth(config.getToken().trim()))
                .build();
        this.sender = config.getSender().trim();
    }

    @Override
    public void sendSms(String phoneNumber, String message, String requestId) {
        SendRequest request = new SendRequest(requestId, List.of(toRecipient(phoneNumber)),
                new SmsContent(sender, message));
        SendResponse response = sendWithRetry(request, phoneNumber);
        JsonNode result = response == null || response.result() == null ? null : response.result().path(0);
        String messageId = result == null ? "" : result.path("message_id").asText("");
        if (messageId.isEmpty()) {
            // The recipient entry says more than the envelope, e.g. NOT_ALLOWED_NUMBER_STOPLIST
            String status = result != null && result.hasNonNull("response_status")
                    ? result.get("response_status").asText()
                    : response == null ? "empty response" : response.status();
            throw new SmsDeliveryException("TurboSMS did not accept the SMS to " + PhoneNumbers.mask(phoneNumber)
                    + ": " + status);
        }
        log.info("SMS accepted by TurboSMS phone={} messageId={}", PhoneNumbers.mask(phoneNumber), messageId);
    }

    private SendResponse sendWithRetry(SendRequest request, String phoneNumber) {
        for (int attempt = 1; ; attempt++) {
            try {
                return send(request);
            } catch (RestClientException ex) {
                // An I/O error at any point (connect, headers, body); a complete but unreadable answer has another cause
                if (!(ex.getCause() instanceof IOException)) {
                    throw new SmsDeliveryException("Unreadable answer from TurboSMS", ex);
                }
                if (attempt >= MAX_ATTEMPTS) {
                    throw new SmsDeliveryException("TurboSMS is not reachable or stopped answering", ex);
                }
                log.warn("No complete answer from TurboSMS, repeating the request phone={} requestId={}",
                        PhoneNumbers.mask(phoneNumber), request.sequenceId());
            }
        }
    }

    private SendResponse send(SendRequest request) {
        return restClient.post()
                .uri(SEND_PATH)
                .contentType(MediaType.APPLICATION_JSON)
                .accept(MediaType.APPLICATION_JSON)
                .body(request)
                .retrieve()
                // Only the status: the default handler puts the response body into the exception message
                .onStatus(HttpStatusCode::isError, (req, res) -> {
                    throw new SmsDeliveryException("TurboSMS answered HTTP " + res.getStatusCode().value());
                })
                .body(SendResponse.class);
    }

    /** TurboSMS takes international numbers without the plus sign. */
    private static String toRecipient(String phoneNumber) {
        return phoneNumber.startsWith("+") ? phoneNumber.substring(1) : phoneNumber;
    }

    private record SendRequest(@JsonProperty("sequence_id") String sequenceId, List<String> recipients,
            SmsContent sms) {
    }

    private record SmsContent(String sender, String text) {
    }

    /** {@code response_result} is an array for an executed request, otherwise {@code null}. */
    private record SendResponse(@JsonProperty("response_code") Integer code,
            @JsonProperty("response_status") String status, @JsonProperty("response_result") JsonNode result) {
    }
}
