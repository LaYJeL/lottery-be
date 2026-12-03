package com.game.lottery.dto;

import lombok.Data;
import lombok.NoArgsConstructor;
import lombok.AllArgsConstructor;
import lombok.Builder;
import jakarta.validation.constraints.Pattern;

import java.time.LocalDate;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class UserUpdateRequest {
    private String firstName;
    private String lastName;
    private String middleName;
    private String phoneNumber;
    /** ISO-3166 alpha-2 code (spec 4.9); null keeps the current value, blank clears it. */
    @Pattern(regexp = "^(\\s*|[A-Z]{2})$", message = "must be an ISO-3166 alpha-2 country code")
    private String country;
    private LocalDate birthDate;
    private String displayName;
    private Boolean emailNotifications;
}
