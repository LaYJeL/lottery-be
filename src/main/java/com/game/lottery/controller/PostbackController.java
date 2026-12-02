package com.game.lottery.controller;

import com.game.lottery.config.NetworksProperties;
import com.game.lottery.security.ratelimit.RateLimited;
import com.game.lottery.service.postback.PostbackService;
import com.game.lottery.service.postback.adapter.PostbackOutcome;
import com.game.lottery.service.postback.adapter.PostbackRequest;
import com.game.lottery.service.postback.adapter.PostbackResponses;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Metrics;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.RestController;

import java.util.regex.Pattern;

/**
 * Public postback endpoint (spec 7.1): no JWT, plain-text responses (7.7). The network code is validated before any
 * database access; the request body is never read.
 */
@RestController
@RequestMapping("/api/public/postback")
public class PostbackController {

    private static final Pattern NETWORK_CODE = Pattern.compile("^[a-z0-9]{2,32}$");

    private final PostbackService postbackService;
    private final NetworksProperties networksProperties;
    private final MeterRegistry meterRegistry;

    public PostbackController(PostbackService postbackService, NetworksProperties networksProperties,
            ObjectProvider<MeterRegistry> meterRegistry) {
        this.postbackService = postbackService;
        this.networksProperties = networksProperties;
        this.meterRegistry = meterRegistry.getIfAvailable(() -> Metrics.globalRegistry);
    }

    @RateLimited("postback")
    @RequestMapping(value = "/{networkCode}", method = { RequestMethod.GET, RequestMethod.POST })
    public ResponseEntity<String> postback(@PathVariable String networkCode, HttpServletRequest request) {
        if (!NETWORK_CODE.matcher(networkCode).matches()) {
            meterRegistry.counter("postback.rejected", "reason", "bad_code").increment();
            return PostbackResponses.of(PostbackOutcome.UNKNOWN_NETWORK);
        }
        String query = request.getQueryString();
        PostbackRequest postback = new PostbackRequest(networkCode, request.getMethod(),
                baseUrl() + request.getRequestURI() + (query != null ? "?" + query : ""), query,
                request.getRemoteAddr(), request.getHeader(HttpHeaders.USER_AGENT));
        return postbackService.handle(postback).toResponse();
    }

    private String baseUrl() {
        String base = networksProperties.getPublicBaseUrl();
        if (base == null) {
            return "";
        }
        return base.endsWith("/") ? base.substring(0, base.length() - 1) : base;
    }
}
