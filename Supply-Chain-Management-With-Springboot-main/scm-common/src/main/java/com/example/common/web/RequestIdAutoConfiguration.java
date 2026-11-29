package com.example.common.web;

import feign.RequestInterceptor;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;

/**
 * Registers {@link RequestIdFilter} first in the servlet chain and forwards the id on Feign calls.
 * Loaded automatically in every servlet service.
 */
@AutoConfiguration
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
public class RequestIdAutoConfiguration {

    @Bean
    public FilterRegistrationBean<RequestIdFilter> requestIdFilter() {
        FilterRegistrationBean<RequestIdFilter> registration = new FilterRegistrationBean<>(new RequestIdFilter());
        registration.setOrder(Ordered.HIGHEST_PRECEDENCE);
        registration.addUrlPatterns("/*");
        return registration;
    }

    /**
     * Service-to-service calls keep the caller's request id, so one id traces a request across services.
     * Only used by services that have Feign on the classpath.
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(name = "feign.RequestInterceptor")
    public static class FeignRequestIdConfiguration {

        @Bean
        public RequestInterceptor requestIdFeignInterceptor() {
            return template -> {
                String requestId = RequestIdFilter.current();
                boolean alreadySet = template.headers().containsKey(RequestIdFilter.HEADER);
                if (requestId != null && !alreadySet) {
                    template.header(RequestIdFilter.HEADER, requestId);
                }
            };
        }
    }
}
