package com.example.billing.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/** One payment recorded on an invoice (table "payments"). */
@Entity
@Table(name = "payments", indexes = @Index(name = "idx_payment_invoice", columnList = "invoice_id"))
@Getter
@Setter
@NoArgsConstructor
public class Payment {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "invoice_id", nullable = false)
    private Invoice invoice;

    @Column(nullable = false, precision = 15, scale = 2)
    private BigDecimal amount;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private PaymentMethod method;

    @Column(length = 100)
    private String reference;

    @Column(name = "paid_at", nullable = false)
    private LocalDateTime paidAt;

    @Column(name = "recorded_by", length = 100)
    private String recordedBy;

    /** Creates a payment for the invoice. Called by Invoice#applyPayment after it has checked the amount. */
    static Payment of(Invoice invoice, BigDecimal amount, PaymentMethod method, String reference, String recordedBy,
            LocalDateTime paidAt) {
        Payment payment = new Payment();
        payment.invoice = invoice;
        payment.amount = amount;
        payment.method = method;
        payment.reference = reference;
        payment.recordedBy = recordedBy;
        payment.paidAt = paidAt;
        return payment;
    }
}
