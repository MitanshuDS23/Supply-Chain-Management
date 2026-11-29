package com.example.springapp.client;

import com.example.common.security.ServiceAuthFeignConfiguration;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;

/**
 * Looks up an account in user-service with the order-service's own SERVICE token, so the check does not
 * depend on what the calling MANAGER is allowed to do in user-service. Short timeouts for this client are
 * set in application.properties under its contextId.
 */
@FeignClient(name = "user-service", contextId = "orderUserClient",
        configuration = ServiceAuthFeignConfiguration.class)
public interface UserClient {

    /** 404 when no account has this username. */
    @GetMapping("/users/{id}")
    UserAccount getUser(@PathVariable("id") String id);
}
