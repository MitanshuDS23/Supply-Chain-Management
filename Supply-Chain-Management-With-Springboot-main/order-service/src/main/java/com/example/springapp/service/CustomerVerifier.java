package com.example.springapp.service;

import com.example.common.web.BadRequestException;
import com.example.common.web.ServiceUnavailableException;
import com.example.springapp.client.UserAccount;
import com.example.springapp.client.UserClient;
import feign.FeignException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.regex.Pattern;

/**
 * Checks in user-service (with a SERVICE token) that a customer id which staff put on a new order belongs to
 * an existing, active CUSTOMER account. An order must never be created for an id that nobody has: whoever
 * registered that username later would see the order, its address, its shipment and its invoice.
 */
@Component
@Slf4j
@RequiredArgsConstructor
public class CustomerVerifier {

    private static final String USER_SERVICE = "user-service";
    /** user-service usernames: letters, digits, '.', '_' and '-'. Anything else cannot be an account. */
    private static final Pattern USERNAME = Pattern.compile("[A-Za-z0-9._-]+");

    private final UserClient userClient;

    /**
     * Checks the customer id and returns the username that is stored on the order.
     *
     * @return the account's username as stored by user-service (which matches ids case-insensitively)
     * @throws BadRequestException         400 for an unknown id, a non-CUSTOMER account or an inactive one
     * @throws ServiceUnavailableException 503 when user-service cannot answer
     */
    public String requireActiveCustomer(String customerId) {
        if (!canBeUsername(customerId)) {
            throw unknown(customerId);
        }
        UserAccount account = loadAccount(customerId);
        if (account == null) {
            throw unknown(customerId);
        }

        String username = customerId;
        boolean idGiven = account.id() != null && !account.id().isBlank();
        if (idGiven) {
            username = account.id().trim();
        }
        if (!username.equalsIgnoreCase(customerId)) {
            log.warn("user-service answered for account '{}' when asked for '{}'; treating it as unknown",
                    username, customerId);
            throw unknown(customerId);
        }
        if (!account.hasCustomerRole()) {
            throw new BadRequestException("Account " + customerId + " is not a CUSTOMER account");
        }
        if (!account.enabled()) {
            throw new BadRequestException("Customer account " + customerId + " is inactive");
        }
        return username;
    }

    /** False for text that cannot be a username. user-service is then not asked at all. */
    private static boolean canBeUsername(String customerId) {
        if (!USERNAME.matcher(customerId).matches()) {
            return false;
        }
        // "." and ".." pass the pattern but are not usernames: inside the URL /users/{id} they mean another path
        boolean onlyDots = customerId.chars().allMatch(character -> character == '.');
        return !onlyDots;
    }

    /** Asks user-service for the account. An unknown id is a 400; any other failure is a 503. */
    private UserAccount loadAccount(String customerId) {
        try {
            return userClient.getUser(customerId);
        } catch (FeignException e) {
            boolean unknownId = e.status() == 404 || e.status() == 400;
            if (unknownId) {
                throw unknown(customerId);
            }
            boolean tokenRefused = e.status() == 401 || e.status() == 403;
            if (tokenRefused) {
                log.error("user-service refused the SERVICE token while checking customer {} (status {}): {}",
                        customerId, e.status(), e.getMessage());
            } else {
                log.warn("Checking customer {} in user-service failed (status {}): {}", customerId, e.status(),
                        e.getMessage());
            }
            throw unavailable(customerId);
        } catch (RuntimeException e) {
            log.warn("Checking customer {} in user-service failed: {}", customerId, e.toString());
            throw unavailable(customerId);
        }
    }

    private static BadRequestException unknown(String customerId) {
        return new BadRequestException("Unknown customer " + customerId);
    }

    private static ServiceUnavailableException unavailable(String customerId) {
        return new ServiceUnavailableException("Cannot verify customer " + customerId + ": " + USER_SERVICE
                + " is unavailable");
    }
}
