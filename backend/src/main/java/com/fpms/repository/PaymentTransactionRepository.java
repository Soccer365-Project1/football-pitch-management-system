package com.fpms.repository;

import com.fpms.dto.response.report.RevenueByPitchTypeResponse;
import com.fpms.dto.response.report.RevenueTrendPointResponse;
import com.fpms.entity.PaymentTransaction;
import com.fpms.entity.enums.PaymentType;
import com.fpms.entity.enums.TransactionStatus;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

@Repository
public interface PaymentTransactionRepository extends JpaRepository<PaymentTransaction, Long>, JpaSpecificationExecutor<PaymentTransaction> {
    Optional<PaymentTransaction> findByTransactionCode(String transactionCode);
    List<PaymentTransaction> findByBookingId(Long bookingId);
    List<PaymentTransaction> findByBookingIdOrderByCreatedAtDesc(Long bookingId);

    Optional<PaymentTransaction> findFirstByBookingIdAndPaymentTypeAndStatusOrderByCreatedAtDesc(
            Long bookingId,
            PaymentType paymentType,
            TransactionStatus status
    );

    @Query("SELECT pt.paymentMethod.code, COUNT(pt), COALESCE(SUM(pt.amount), 0) " +
           "FROM PaymentTransaction pt " +
           "WHERE pt.createdAt >= :startDateTime AND pt.createdAt <= :endDateTime " +
           "AND pt.status = :status " +
           "GROUP BY pt.paymentMethod.code")
    List<Object[]> aggregateTransactionsByPaymentMethodBetweenDates(
            @Param("startDateTime") LocalDateTime startDateTime,
            @Param("endDateTime") LocalDateTime endDateTime,
            @Param("status") TransactionStatus status);

    // ==================== DOANH THU THỰC THU (NET CASH FLOW) ====================

    record BookingRevenue(Long bookingId, BigDecimal revenue) {}

    @Query("SELECT COALESCE(SUM(CASE " +
           "  WHEN pt.paymentType = com.fpms.entity.enums.PaymentType.REFUND THEN -pt.amount " +
           "  ELSE pt.amount END), 0) " +
           "FROM PaymentTransaction pt " +
           "JOIN pt.booking b " +
           "WHERE pt.status = com.fpms.entity.enums.TransactionStatus.SUCCESS " +
           "AND b.isDeleted = false " +
           "AND b.bookingDate BETWEEN :startDate AND :endDate")
    BigDecimal sumNetRevenueByBookingDateBetween(
            @Param("startDate") LocalDate startDate,
            @Param("endDate") LocalDate endDate);

    @Query("SELECT new com.fpms.dto.response.report.RevenueTrendPointResponse(" +
           "  b.bookingDate, " +
           "  SUM(CASE WHEN pt.paymentType = com.fpms.entity.enums.PaymentType.REFUND THEN -pt.amount ELSE pt.amount END), " +
           "  COUNT(DISTINCT CASE WHEN b.status <> com.fpms.entity.enums.BookingStatus.REFUNDED THEN b.id ELSE null END)) " +
           "FROM PaymentTransaction pt " +
           "JOIN pt.booking b " +
           "WHERE pt.status = com.fpms.entity.enums.TransactionStatus.SUCCESS " +
           "AND b.isDeleted = false " +
           "AND b.bookingDate BETWEEN :startDate AND :endDate " +
           "GROUP BY b.bookingDate " +
           "ORDER BY b.bookingDate ASC")
    List<RevenueTrendPointResponse> findDailyNetRevenueByBookingDateBetween(
            @Param("startDate") LocalDate startDate,
            @Param("endDate") LocalDate endDate);

    @Query("SELECT new com.fpms.dto.response.report.RevenueByPitchTypeResponse(" +
           "  pitchType.id, " +
           "  pitchType.name, " +
           "  SUM(CASE WHEN pt.paymentType = com.fpms.entity.enums.PaymentType.REFUND THEN -pt.amount ELSE pt.amount END), " +
           "  COUNT(DISTINCT CASE WHEN b.status <> com.fpms.entity.enums.BookingStatus.REFUNDED THEN b.id ELSE null END)) " +
           "FROM PaymentTransaction pt " +
           "JOIN pt.booking b " +
           "JOIN b.pitch p " +
           "JOIN p.pitchType pitchType " +
           "WHERE pt.status = com.fpms.entity.enums.TransactionStatus.SUCCESS " +
           "AND b.isDeleted = false " +
           "AND b.bookingDate BETWEEN :startDate AND :endDate " +
           "GROUP BY pitchType.id, pitchType.name " +
           "HAVING SUM(CASE WHEN pt.paymentType = com.fpms.entity.enums.PaymentType.REFUND THEN -pt.amount ELSE pt.amount END) > 0")
    List<RevenueByPitchTypeResponse> findNetRevenueByPitchTypeAndBookingDateBetween(
            @Param("startDate") LocalDate startDate,
            @Param("endDate") LocalDate endDate);

    @Query("SELECT new com.fpms.repository.PaymentTransactionRepository$BookingRevenue(" +
           "  pt.booking.id, " +
           "  SUM(CASE WHEN pt.paymentType = com.fpms.entity.enums.PaymentType.REFUND THEN -pt.amount ELSE pt.amount END)) " +
           "FROM PaymentTransaction pt " +
           "WHERE pt.booking.id IN :bookingIds " +
           "AND pt.status = com.fpms.entity.enums.TransactionStatus.SUCCESS " +
           "GROUP BY pt.booking.id")
    List<BookingRevenue> findNetRevenueByBookingIds(@Param("bookingIds") Collection<Long> bookingIds);
}
