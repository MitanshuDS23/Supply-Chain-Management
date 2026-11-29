package com.example.springapp.service;

import com.example.common.web.BadRequestException;
import com.example.common.web.ServiceUnavailableException;
import com.example.springapp.client.UserAccount;
import com.example.springapp.client.UserClient;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import static com.example.springapp.service.OrdersServiceTest.feignError;
import static com.example.springapp.service.OrdersServiceTest.readTimeout;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class CustomerVerifierTest {

    @Mock
    UserClient userClient;

    CustomerVerifier verifier;

    @BeforeEach
    void setUp() {
        verifier = new CustomerVerifier(userClient);
    }

    @Test
    void activeCustomerIsAcceptedUnderItsStoredUsername() {
        when(userClient.getUser("Bob")).thenReturn(new UserAccount("bob", "CUSTOMER", "customer", true, null));
        assertThat(verifier.requireActiveCustomer("Bob")).isEqualTo("bob");
    }

    @Test
    void unknownAccountIs400() {
        when(userClient.getUser("ghost")).thenThrow(feignError(404, "{\"message\":\"User not found\"}"));
        assertThatThrownBy(() -> verifier.requireActiveCustomer("ghost"))
                .isInstanceOf(BadRequestException.class)
                .hasMessage("Unknown customer ghost");
    }

    @Test
    void nonCustomerAndInactiveAccountsAre400() {
        when(userClient.getUser("supplier"))
                .thenReturn(new UserAccount("supplier", "SUPPLIER", "supplier", true, null));
        when(userClient.getUser("gone")).thenReturn(new UserAccount("gone", "CUSTOMER", "customer", false, null));

        assertThatThrownBy(() -> verifier.requireActiveCustomer("supplier"))
                .isInstanceOf(BadRequestException.class)
                .hasMessage("Account supplier is not a CUSTOMER account");
        assertThatThrownBy(() -> verifier.requireActiveCustomer("gone"))
                .isInstanceOf(BadRequestException.class)
                .hasMessage("Customer account gone is inactive");
    }

    @Test
    void responseWithoutAnActiveFlagFailsClosed() {
        when(userClient.getUser("bob")).thenReturn(new UserAccount("bob", "CUSTOMER", null, null, null));
        assertThatThrownBy(() -> verifier.requireActiveCustomer("bob")).isInstanceOf(BadRequestException.class);
    }

    @Test
    void answerForAnotherAccountIsTreatedAsUnknown() {
        when(userClient.getUser("bob")).thenReturn(new UserAccount("alice", "CUSTOMER", "customer", true, null));
        assertThatThrownBy(() -> verifier.requireActiveCustomer("bob"))
                .isInstanceOf(BadRequestException.class)
                .hasMessage("Unknown customer bob");
    }

    @ParameterizedTest
    @ValueSource(strings = { "../users", "a/b", "bob smith", "x@y", "..", "%2e" })
    void idsThatCannotBeUsernamesAre400WithoutARemoteCall(String id) {
        assertThatThrownBy(() -> verifier.requireActiveCustomer(id))
                .isInstanceOf(BadRequestException.class)
                .hasMessage("Unknown customer " + id);
        verifyNoInteractions(userClient);
    }

    @Test
    void userServiceUnavailableOrRefusingTheServiceTokenIs503() {
        when(userClient.getUser("a")).thenThrow(readTimeout());
        when(userClient.getUser("b")).thenThrow(feignError(503, "Load balancer does not contain an instance"));
        when(userClient.getUser("c")).thenThrow(feignError(403, "{\"message\":\"Forbidden\"}"));
        when(userClient.getUser("d")).thenThrow(new IllegalStateException("decoder"));

        for (String id : new String[] { "a", "b", "c", "d" }) {
            assertThatThrownBy(() -> verifier.requireActiveCustomer(id))
                    .isInstanceOf(ServiceUnavailableException.class)
                    .hasMessage("Cannot verify customer " + id + ": user-service is unavailable");
        }
    }

    // ------------------------------------------------------------------ user-service JSON

    @Test
    void readsTheUserJsonOfUserService() throws Exception {
        // exactly what user-service's UserResponse serializes to
        String json = "{\"id\":\"bob\",\"fullName\":\"Bob B\",\"email\":\"bob@scm.local\",\"role\":\"CUSTOMER\","
                + "\"type\":\"customer\",\"isActive\":true,\"createdAt\":\"2026-11-16T10:00:00Z\","
                + "\"lastLoginAt\":null,\"supplierId\":null}";

        UserAccount account = new ObjectMapper().readValue(json, UserAccount.class);

        assertThat(account.id()).isEqualTo("bob");
        assertThat(account.hasCustomerRole()).isTrue();
        assertThat(account.enabled()).isTrue();
    }

    @Test
    void acceptsTheActiveAliasAndTheLegacyType() throws Exception {
        ObjectMapper mapper = new ObjectMapper();

        UserAccount legacy = mapper.readValue(
                "{\"id\":\"bob\",\"type\":\"customer\",\"active\":true}", UserAccount.class);
        UserAccount inactive = mapper.readValue(
                "{\"id\":\"bob\",\"role\":\"CUSTOMER\",\"isActive\":false,\"active\":true}", UserAccount.class);
        UserAccount manager = mapper.readValue(
                "{\"id\":\"m\",\"role\":\"MANAGER\",\"type\":\"customer\",\"isActive\":true}", UserAccount.class);

        assertThat(legacy.hasCustomerRole()).isTrue();
        assertThat(legacy.enabled()).isTrue();
        assertThat(inactive.enabled()).isFalse();
        assertThat(manager.hasCustomerRole()).isFalse();
    }
}
