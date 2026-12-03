package com.game.lottery.controller;

import com.game.lottery.dto.offerwall.OfferwallProviderDto;
import com.game.lottery.dto.offerwall.OfferwallUrlResponse;
import com.game.lottery.security.CurrentUser;
import com.game.lottery.security.ratelimit.RateLimited;
import com.game.lottery.service.offerwall.OfferwallService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/** Offerwall providers and the per-user iframe URL (spec 9.2). */
@RestController
@RequestMapping("/api/v1/offerwall")
@RequiredArgsConstructor
public class OfferwallController {

    private final OfferwallService offerwallService;

    @RateLimited("read")
    @GetMapping("/providers")
    public List<OfferwallProviderDto> providers() {
        return offerwallService.providers();
    }

    @RateLimited("offerwall")
    @GetMapping("/{provider}")
    public OfferwallUrlResponse url(@PathVariable String provider) {
        return offerwallService.url(CurrentUser.get(), provider);
    }
}
