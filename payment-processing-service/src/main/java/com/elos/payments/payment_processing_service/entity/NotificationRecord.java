package com.elos.payments.payment_processing_service.entity;

import jakarta.persistence.*;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.Instant;

@Entity
@Table(
        name = "notification_records",
        uniqueConstraints = @UniqueConstraint(name = "uq_notification_event_id", columnNames = "eventId")
)
@Data
@NoArgsConstructor
public class NotificationRecord {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, length = 64)
    private String eventId;

    @Column(nullable = false, length = 64)
    private String transactionReferenceId;

    @Column(nullable = false, length = 24)
    private String status;

    @Column(nullable = false, length = 255)
    private String message;

    @Column(nullable = false, length = 24)
    private String deliveryStatus;

    @Column(nullable = false)
    private Instant receivedAt = Instant.now();
}
