package com.game.lottery.service;

import com.game.lottery.util.PhoneNumbers;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;

/**
 * Local development SMS stub (spec 4.8). Logs only the masked recipient, never the message or code: read the code
 * from {@code lottery.verification_codes} instead.
 */
@Slf4j
@Service
@Profile("local")
public class MockSmsService implements SmsService {

    @Override
    public void sendSms(String phoneNumber, String message) {
        log.info("Mock SMS to {}", PhoneNumbers.mask(phoneNumber));
    }
}
