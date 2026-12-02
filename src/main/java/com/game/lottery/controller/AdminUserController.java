package com.game.lottery.controller;

import com.game.lottery.dto.admin.AdminPhoneVerificationDto;
import com.game.lottery.dto.admin.PhoneVerificationOverrideRequest;
import com.game.lottery.service.phone.PhoneVerificationBindingService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

/** Admin user operations (spec 4.8 step 6, 9.2). */
@RestController
@RequestMapping("/api/v1/admin/users")
@PreAuthorize("hasRole('ADMIN')")
@RequiredArgsConstructor
public class AdminUserController {

    private final PhoneVerificationBindingService phoneVerificationBindingService;

    /** Audited override of a user's phone verification (the P0 way to verify real users while SMS is disabled). */
    @PutMapping("/{userId}/phone-verification")
    public AdminPhoneVerificationDto overridePhoneVerification(@PathVariable UUID userId,
            @Valid @RequestBody PhoneVerificationOverrideRequest request) {
        return phoneVerificationBindingService.overrideByAdmin(userId, request.verified(), request.reason());
    }
}
