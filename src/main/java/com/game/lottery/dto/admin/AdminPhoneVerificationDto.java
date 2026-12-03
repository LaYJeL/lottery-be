package com.game.lottery.dto.admin;

import java.util.UUID;

/** Result of an admin phone verification override (spec 9.2); {@code phone} is masked, e.g. {@code +380*****67}. */
public record AdminPhoneVerificationDto(UUID userId, String phone, boolean phoneVerified) {
}
