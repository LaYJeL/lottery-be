package com.game.lottery.controller;

import com.game.lottery.config.ClicksProperties;
import com.game.lottery.dto.offer.OfferClickResponse;
import com.game.lottery.dto.offer.OfferDto;
import com.game.lottery.security.CurrentUser;
import com.game.lottery.security.ratelimit.RateLimited;
import com.game.lottery.service.offer.ClickRequestContext;
import com.game.lottery.service.offer.ClickService;
import com.game.lottery.service.offer.OfferService;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

/** Offers for the current user and click tracking (spec 9.2). */
@RestController
@RequestMapping("/api/v1/offers")
@RequiredArgsConstructor
public class OfferController {

    private final OfferService offerService;
    private final ClickService clickService;
    private final ClicksProperties clicksProperties;

    /** Fixed order {@code sort_order ASC, created_at DESC}; {@code sort} is ignored. */
    @RateLimited("read")
    @GetMapping
    public Page<OfferDto> list(Pageable pageable) {
        return offerService.listVisible(CurrentUser.get(), pageable);
    }

    /** Records a click and returns the redirect URL with {@code {click_id}} substituted. */
    @RateLimited("click")
    @PostMapping("/{offerId}/click")
    @ResponseStatus(HttpStatus.CREATED)
    public OfferClickResponse click(@PathVariable UUID offerId, HttpServletRequest request) {
        String geoHeader = clicksProperties.getGeoCountryHeader();
        ClickRequestContext context = new ClickRequestContext(request.getRemoteAddr(),
                request.getHeader(HttpHeaders.USER_AGENT),
                StringUtils.hasText(geoHeader) ? request.getHeader(geoHeader.trim()) : null);
        return clickService.createClick(CurrentUser.get(), offerId, context);
    }
}
