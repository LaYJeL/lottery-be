package com.game.lottery.service.offer;

import org.springframework.stereotype.Component;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.UUID;

/** Builds an offer's redirect URL (spec 9.2): {@code {click_id}} replaced by the URL-encoded click id. */
@Component
public class TrackingUrlBuilder {

    public static final String CLICK_ID_PLACEHOLDER = "{click_id}";

    public String build(String template, UUID clickId) {
        return template.replace(CLICK_ID_PLACEHOLDER, URLEncoder.encode(clickId.toString(), StandardCharsets.UTF_8));
    }
}
