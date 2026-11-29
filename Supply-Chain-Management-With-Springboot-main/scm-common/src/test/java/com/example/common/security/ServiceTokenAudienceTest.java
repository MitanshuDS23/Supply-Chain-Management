package com.example.common.security;

import feign.Request;
import feign.RequestTemplate;
import feign.Target;
import io.jsonwebtoken.JwtException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ServiceTokenAudienceTest {

    private final JwtService jwt = new JwtService(props());

    private static JwtProperties props() {
        JwtProperties p = new JwtProperties();
        p.getJwt().setSecret("test-secret-test-secret-test-secret-0123456789");
        return p;
    }

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void serviceTokenIsOnlyAcceptedByItsAudience() {
        String token = jwt.generateServiceToken("order-service", "inventory-service");
        assertThat(jwt.parse(token, "inventory-service").hasRole(Roles.SERVICE)).isTrue();
        assertThat(jwt.parse(token, "INVENTORY-SERVICE").username()).isEqualTo("order-service");
        assertThatThrownBy(() -> jwt.parse(token, "user-service")).isInstanceOf(JwtException.class);
    }

    @Test
    void serviceTokenWithoutAudienceIsRejected() {
        String token = jwt.generateServiceToken("order-service");
        assertThatThrownBy(() -> jwt.parse(token, "inventory-service")).isInstanceOf(JwtException.class);
    }

    @Test
    void userTokensNeedNoAudience() {
        String token = jwt.generateToken("alice", "a@x.io", List.of(Roles.CUSTOMER));
        assertThat(jwt.parse(token, "order-service").username()).isEqualTo("alice");
    }

    @Test
    void filterAcceptsLowerCaseSchemeAndRejectsForeignServiceToken() throws Exception {
        JwtAuthenticationFilter filter = new JwtAuthenticationFilter(jwt, "order-service");

        MockHttpServletRequest ok = new MockHttpServletRequest("GET", "/orders");
        ok.addHeader("Authorization", "bearer " + jwt.generateToken("alice", null, List.of(Roles.CUSTOMER)));
        filter.doFilter(ok, new MockHttpServletResponse(), new MockFilterChain());
        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNotNull();
        SecurityContextHolder.clearContext();

        MockHttpServletRequest foreign = new MockHttpServletRequest("GET", "/orders");
        foreign.addHeader("Authorization", "Bearer " + jwt.generateServiceToken("x", "inventory-service"));
        filter.doFilter(foreign, new MockHttpServletResponse(), new MockFilterChain());
        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
        assertThat(foreign.getAttribute("jwt_error")).isNotNull();
    }

    @Test
    void forwardingInterceptorMintsATargetScopedTokenInsteadOfForwardingAServiceToken() {
        String inbound = jwt.generateServiceToken("shipment-service", "order-service");
        var auth = new UsernamePasswordAuthenticationToken(jwt.parse(inbound), inbound,
                List.of(new SimpleGrantedAuthority("ROLE_SERVICE")));
        SecurityContextHolder.getContext().setAuthentication(auth);

        RequestTemplate template = new RequestTemplate();
        template.feignTarget(new Target.HardCodedTarget<>(Object.class, "inventory-service", "http://inventory"));
        new FeignAuthForwardingInterceptor(jwt, "order-service").apply(template);

        String sent = template.headers().get("Authorization").iterator().next().substring(7);
        assertThat(sent).isNotEqualTo(inbound);
        assertThat(jwt.parse(sent, "inventory-service").username()).isEqualTo("order-service");
    }

    @Test
    void forwardingInterceptorForwardsUserTokens() {
        String user = jwt.generateToken("alice", null, List.of(Roles.CUSTOMER));
        var auth = new UsernamePasswordAuthenticationToken(jwt.parse(user), user,
                List.of(new SimpleGrantedAuthority("ROLE_CUSTOMER")));
        SecurityContextHolder.getContext().setAuthentication(auth);
        RequestTemplate template = new RequestTemplate();
        template.feignTarget(new Target.HardCodedTarget<>(Object.class, "inventory-service", "http://inventory"));
        new FeignAuthForwardingInterceptor(jwt, "order-service").apply(template);
        assertThat(template.headers().get("Authorization").iterator().next()).isEqualTo("Bearer " + user);
    }

    @Test
    void unlinkedSupplierHasNoParty() {
        AuthUser unlinked = new AuthUser("sup-1003", null, List.of(Roles.SUPPLIER), null);
        AuthUser linked = new AuthUser("acme", null, List.of(Roles.SUPPLIER), "SUP-1003");
        AuthUser customer = new AuthUser("alice", null, List.of(Roles.CUSTOMER), null);
        assertThat(unlinked.partyId()).isEqualTo(AuthUser.UNLINKED_SUPPLIER);
        assertThat(unlinked.hasParty()).isFalse();
        assertThat(linked.partyId()).isEqualTo("SUP-1003");
        assertThat(customer.partyId()).isEqualTo("alice");
    }
}
