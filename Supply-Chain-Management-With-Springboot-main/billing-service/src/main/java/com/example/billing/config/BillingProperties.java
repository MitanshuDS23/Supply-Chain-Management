package com.example.billing.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

import java.math.BigDecimal;

/**
 * The billing settings of application.properties (prefix "billing"):
 * <pre>
 * billing.tax-rate            tax rate used when a request gives none, between 0 and 1
 * billing.payment-terms-days  days until an invoice is due when a request gives no due date
 * billing.overdue-cron        when the daily overdue check runs
 * </pre>
 * A wrong value stops the service at start-up.
 */
@ConfigurationProperties(prefix = "billing")
public record BillingProperties(@DefaultValue("0.18") BigDecimal taxRate,
        @DefaultValue("30") int paymentTermsDays,
        @DefaultValue("0 0 1 * * *") String overdueCron) {

    public BillingProperties {
        boolean taxRateOutOfRange = taxRate == null || taxRate.signum() < 0 || taxRate.compareTo(BigDecimal.ONE) > 0;
        if (taxRateOutOfRange) {
            throw new IllegalArgumentException("billing.tax-rate must be between 0 and 1, was " + taxRate);
        }
        if (paymentTermsDays < 0) {
            throw new IllegalArgumentException("billing.payment-terms-days must be >= 0, was " + paymentTermsDays);
        }
    }
}
