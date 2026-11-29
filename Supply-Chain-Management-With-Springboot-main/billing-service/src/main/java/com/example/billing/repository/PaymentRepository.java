package com.example.billing.repository;

import com.example.billing.domain.Payment;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

/** Database access for payments. */
public interface PaymentRepository extends JpaRepository<Payment, Long> {

    List<Payment> findByInvoice_IdOrderByPaidAtAscIdAsc(Long invoiceId);

    boolean existsByInvoice_Id(Long invoiceId);
}
