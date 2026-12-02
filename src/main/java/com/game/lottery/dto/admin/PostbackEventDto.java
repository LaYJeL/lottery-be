package com.game.lottery.dto.admin;

import com.game.lottery.enums.PostbackEventKind;
import com.game.lottery.enums.PostbackProcessingStatus;

import java.time.Instant;
import java.util.UUID;

/** One raw postback log row for admins (spec 9.2); {@code rawQuery} was redacted before it was stored. */
public record PostbackEventDto(
        UUID id,
        String networkCode,
        Instant receivedAt,
        String remoteIp,
        String httpMethod,
        String rawQuery,
        boolean sampled,
        Boolean signatureValid,
        Boolean ipAllowed,
        PostbackEventKind eventKind,
        String providerEventKey,
        String conversionRef,
        PostbackProcessingStatus processingStatus,
        String errorMessage,
        UUID conversionId,
        Instant processedAt) {
}
