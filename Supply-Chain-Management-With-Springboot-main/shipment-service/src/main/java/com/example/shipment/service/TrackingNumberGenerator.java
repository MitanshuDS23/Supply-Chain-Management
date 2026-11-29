package com.example.shipment.service;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.security.SecureRandom;
import java.time.Clock;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;

/** Generates tracking numbers of the form {@code SHP-yyyyMMdd-XXXXXX} (6 random uppercase letters or digits). */
@Component
@RequiredArgsConstructor
public class TrackingNumberGenerator {

    private static final String ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789";
    private static final int SUFFIX_LENGTH = 6;
    private static final DateTimeFormatter DATE = DateTimeFormatter.BASIC_ISO_DATE;

    private final SecureRandom random = new SecureRandom();
    private final Clock clock;

    public String next() {
        String today = LocalDate.now(clock).format(DATE);
        StringBuilder trackingNumber = new StringBuilder("SHP-").append(today).append('-');
        for (int i = 0; i < SUFFIX_LENGTH; i++) {
            int position = random.nextInt(ALPHABET.length());
            trackingNumber.append(ALPHABET.charAt(position));
        }
        return trackingNumber.toString();
    }
}
