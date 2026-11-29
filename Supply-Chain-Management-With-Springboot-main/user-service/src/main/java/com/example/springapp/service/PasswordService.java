package com.example.springapp.service;

import com.example.common.web.BadRequestException;
import com.example.springapp.dto.ValidationPatterns;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.regex.Pattern;

/**
 * Hashes and checks passwords (BCrypt).
 *
 * <p>Old data can still hold a password as plain text. Such a value is compared directly with the typed
 * password; when they are equal the result is {@link Match#LEGACY_MATCH}, and the caller then stores the BCrypt
 * hash instead.
 */
@Component
public class PasswordService {

    /** Result of a password check. LEGACY_MATCH: correct, but the stored value is still plain text. */
    public enum Match { MATCH, LEGACY_MATCH, NO_MATCH }

    private static final Pattern BCRYPT = Pattern.compile("^\\$2[aby]\\$\\d{2}\\$[./A-Za-z0-9]{53}$");

    private final PasswordEncoder encoder;
    /** A hash to check against when the account does not exist, so that the answer takes just as long. */
    private final String dummyHash;

    public PasswordService(PasswordEncoder encoder) {
        this.encoder = encoder;
        this.dummyHash = encoder.encode("timing-equaliser-not-a-real-password");
    }

    /** The BCrypt hash of a new password. 400 when the password breaks the password rules. */
    public String hash(String rawPassword) {
        requireValid(rawPassword);
        return encoder.encode(rawPassword);
    }

    /**
     * The BCrypt hash of an old plain-text password that just matched at login. The password rules are not
     * checked here: the user is not choosing a password, so a short old one must not make the login fail.
     */
    public String hashLegacy(String rawPassword) {
        return encoder.encode(rawPassword);
    }

    public static boolean isBcryptHash(String stored) {
        return stored != null && BCRYPT.matcher(stored).matches();
    }

    /** Compares the typed password with the stored value: a BCrypt hash, or plain text in old data. */
    public Match verify(String rawPassword, String stored) {
        if (rawPassword == null || rawPassword.isEmpty() || stored == null || stored.isEmpty()) {
            return Match.NO_MATCH;
        }
        if (isBcryptHash(stored)) {
            return encoder.matches(rawPassword, stored) ? Match.MATCH : Match.NO_MATCH;
        }
        // Old plain-text value. MessageDigest.isEqual takes the same time whether the texts are equal or not.
        boolean equal = MessageDigest.isEqual(rawPassword.getBytes(StandardCharsets.UTF_8),
                stored.getBytes(StandardCharsets.UTF_8));
        return equal ? Match.LEGACY_MATCH : Match.NO_MATCH;
    }

    /** Takes the same CPU time as a real check (used when the account does not exist). */
    public void simulateVerification(String rawPassword) {
        String password = rawPassword == null ? "" : rawPassword;
        encoder.matches(password, dummyHash);
    }

    /** The rules for every new password: not blank and 8 to 72 characters long. */
    public static void requireValid(String rawPassword) {
        if (rawPassword == null || rawPassword.isBlank()) {
            throw new BadRequestException("Password is required");
        }
        if (rawPassword.length() < ValidationPatterns.PASSWORD_MIN
                || rawPassword.length() > ValidationPatterns.PASSWORD_MAX) {
            throw new BadRequestException(ValidationPatterns.PASSWORD_MESSAGE);
        }
    }
}
