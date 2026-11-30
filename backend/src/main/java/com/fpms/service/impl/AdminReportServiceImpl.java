package com.fpms.service.impl;

import com.fpms.dto.request.ReportFilterRequest;
import com.fpms.dto.response.report.*;
import com.fpms.entity.enums.BookingStatus;
import com.fpms.entity.enums.RoleName;
import com.fpms.entity.enums.UserStatus;
import com.fpms.exception.AppException;
import com.fpms.exception.ErrorCode;
import com.fpms.repository.BookingRepository;
import com.fpms.repository.PaymentTransactionRepository;
import com.fpms.repository.UserRepository;
import com.fpms.service.AdminReportService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.YearMonth;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.function.Function;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class AdminReportServiceImpl implements AdminReportService {

    private static final Set<BookingStatus> ACTIVE_STATUSES = EnumSet.of(
            BookingStatus.CONFIRMED,
            BookingStatus.IN_PROGRESS,
            BookingStatus.WAITING_APPROVAL,
            BookingStatus.WAITING_CANCELLATION,
            BookingStatus.PENDING_HOLD
    );

    private static final Set<BookingStatus> CANCELLED_STATUSES = EnumSet.of(
            BookingStatus.CANCELLED,
            BookingStatus.REFUNDED
    );

    private final BookingRepository bookingRepository;
    private final PaymentTransactionRepository paymentTransactionRepository;
    private final UserRepository userRepository;

    @Override
    public DashboardSummaryResponse getDashboardSummary(ReportFilterRequest filterRequest) {
        validateDateRange(filterRequest);

        LocalDate startDate = filterRequest.getStartDate();
        LocalDate endDate = filterRequest.getEndDate();
        long daysSpan = ChronoUnit.DAYS.between(startDate, endDate) + 1;
        LocalDate prevEndDate = startDate.minusDays(1);
        LocalDate prevStartDate = prevEndDate.minusDays(daysSpan - 1);

        // 1. Doanh thu thực thu kỳ hiện tại và kỳ trước (từ payment_transactions)
        BigDecimal currentRevenue = getNetRevenue(startDate, endDate);
        BigDecimal previousRevenue = getNetRevenue(prevStartDate, prevEndDate);
        Double revenueGrowthRate = calculateGrowthRate(currentRevenue, previousRevenue);

        // 2. Thống kê số lượng đơn theo trạng thái
        BookingCountSummary currentCounts = getBookingCounts(startDate, endDate);
        BookingCountSummary previousCounts = getBookingCounts(prevStartDate, prevEndDate);

        double cancellationRate = calculatePercent(currentCounts.cancelled(), currentCounts.total());
        double prevCancellationRate = calculatePercent(previousCounts.cancelled(), previousCounts.total());
        double cancellationRateDiff = roundToTwoDecimals(cancellationRate - prevCancellationRate);

        // 3. Thống kê khách hàng mới & tỷ lệ khách quay lại
        long newCustomersCount = userRepository.countByIsDeletedFalseAndRoleRoleNameAndCreatedAtBetween(
                RoleName.ROLE_CUSTOMER,
                startDate.atStartOfDay(),
                endDate.atTime(LocalTime.MAX)
        );
        long distinctCustomers = bookingRepository.countDistinctCustomersBetweenDates(startDate, endDate);
        long repeatCustomers = bookingRepository.countRepeatCustomersBetweenDates(startDate, endDate);
        double repeatCustomerRate = calculatePercent(repeatCustomers, distinctCustomers);

        return DashboardSummaryResponse.builder()
                .currentRevenue(currentRevenue)
                .previousRevenue(previousRevenue)
                .revenueGrowthRate(revenueGrowthRate)
                .totalBookings(currentCounts.total())
                .completedBookings(currentCounts.completed())
                .confirmedBookings(currentCounts.active())
                .cancelledBookings(currentCounts.cancelled())
                .cancellationRate(cancellationRate)
                .previousCancellationRate(prevCancellationRate)
                .cancellationRateDiff(cancellationRateDiff)
                .newCustomersCount(newCustomersCount)
                .repeatCustomerRate(repeatCustomerRate)
                .build();
    }

    @Override
    public List<RevenueTrendPointResponse> getRevenueTrend(ReportFilterRequest filterRequest) {
        validateDateRange(filterRequest);

        LocalDate startDate = filterRequest.getStartDate();
        LocalDate endDate = filterRequest.getEndDate();

        Map<LocalDate, RevenueTrendPointResponse> revenueByDate = paymentTransactionRepository
                .findDailyNetRevenueByBookingDateBetween(startDate, endDate)
                .stream()
                .collect(Collectors.toMap(RevenueTrendPointResponse::getDate, Function.identity()));

        List<RevenueTrendPointResponse> result = new ArrayList<>();
        for (LocalDate date = startDate; !date.isAfter(endDate); date = date.plusDays(1)) {
            RevenueTrendPointResponse point = revenueByDate.get(date);
            result.add(RevenueTrendPointResponse.builder()
                    .date(date)
                    .dayName(getDayOfWeekName(date.getDayOfWeek()))
                    .revenue(point != null ? point.getRevenue() : BigDecimal.ZERO)
                    .bookingCount(point != null ? point.getBookingCount() : 0L)
                    .build());
        }
        return result;
    }

    @Override
    public List<BookingFrequencyResponse> getBookingFrequency(ReportFilterRequest filterRequest) {
        validateDateRange(filterRequest);

        Map<DayOfWeek, Long> countsByDayOfWeek = new EnumMap<>(DayOfWeek.class);
        for (BookingRepository.DailyCount row : bookingRepository.getDailyBookingCountBetweenDates(
                filterRequest.getStartDate(), filterRequest.getEndDate())) {
            countsByDayOfWeek.merge(row.date().getDayOfWeek(), row.count(), Long::sum);
        }

        return Arrays.stream(DayOfWeek.values())
                .map(dow -> BookingFrequencyResponse.builder()
                        .dayOfWeekIndex(dow.getValue())
                        .dayOfWeekName(getDayOfWeekName(dow))
                        .bookingCount(countsByDayOfWeek.getOrDefault(dow, 0L))
                        .build())
                .toList();
    }

    @Override
    public List<RevenueByPitchTypeResponse> getRevenueByPitchType(ReportFilterRequest filterRequest) {
        validateDateRange(filterRequest);

        List<RevenueByPitchTypeResponse> items = paymentTransactionRepository
                .findNetRevenueByPitchTypeAndBookingDateBetween(
                        filterRequest.getStartDate(), filterRequest.getEndDate());

        BigDecimal totalRevenue = items.stream()
                .map(RevenueByPitchTypeResponse::getRevenue)
                .filter(Objects::nonNull)
                .reduce(BigDecimal.ZERO, BigDecimal::add);

        items.forEach(item -> {
            BigDecimal revenue = item.getRevenue() != null ? item.getRevenue() : BigDecimal.ZERO;
            item.setRevenue(revenue);
            item.setPercentage(calculatePercent(revenue, totalRevenue));
        });

        return items;
    }

    @Override
    public UserStatisticResponse getUserStatistic() {
        LocalDateTime startOfMonth = YearMonth.now().atDay(1).atStartOfDay();
        LocalDateTime now = LocalDateTime.now();

        return UserStatisticResponse.builder()
                .totalUsers(userRepository.countByIsDeletedFalse())
                .totalCustomers(userRepository.countByIsDeletedFalseAndRoleRoleName(RoleName.ROLE_CUSTOMER))
                .totalStaffs(userRepository.countByIsDeletedFalseAndRoleRoleName(RoleName.ROLE_STAFF))
                .totalLockedUsers(userRepository.countByIsDeletedFalseAndStatus(UserStatus.LOCKED))
                .newUsersThisMonth(userRepository.countByIsDeletedFalseAndCreatedAtBetween(startOfMonth, now))
                .build();
    }

    // ==================== HELPER METHODS ====================

    private void validateDateRange(ReportFilterRequest request) {
        if (request == null || request.getStartDate() == null || request.getEndDate() == null
                || request.getStartDate().isAfter(request.getEndDate())) {
            throw new AppException(ErrorCode.INVALID_DATE_RANGE);
        }
    }

    private BigDecimal getNetRevenue(LocalDate startDate, LocalDate endDate) {
        BigDecimal revenue = paymentTransactionRepository.sumNetRevenueByBookingDateBetween(startDate, endDate);
        return revenue != null ? revenue : BigDecimal.ZERO;
    }

    private BookingCountSummary getBookingCounts(LocalDate startDate, LocalDate endDate) {
        long total = 0L;
        long completed = 0L;
        long active = 0L;
        long cancelled = 0L;

        for (BookingRepository.StatusCount row : bookingRepository.countBookingsByStatusBetweenDates(startDate, endDate)) {
            long count = row.count() != null ? row.count() : 0L;
            total += count;
            if (row.status() == BookingStatus.COMPLETED) {
                completed += count;
            } else if (ACTIVE_STATUSES.contains(row.status())) {
                active += count;
            } else if (CANCELLED_STATUSES.contains(row.status())) {
                cancelled += count;
            }
        }
        return new BookingCountSummary(total, completed, active, cancelled);
    }

    private Double calculateGrowthRate(BigDecimal current, BigDecimal previous) {
        if (previous.compareTo(BigDecimal.ZERO) == 0) {
            return current.compareTo(BigDecimal.ZERO) > 0 ? 100.0 : 0.0;
        }
        return current.subtract(previous)
                .multiply(BigDecimal.valueOf(100))
                .divide(previous, 2, RoundingMode.HALF_UP)
                .doubleValue();
    }

    private double calculatePercent(BigDecimal part, BigDecimal total) {
        if (part == null || total == null || total.compareTo(BigDecimal.ZERO) <= 0) {
            return 0.0;
        }
        return part.multiply(BigDecimal.valueOf(100))
                .divide(total, 2, RoundingMode.HALF_UP)
                .doubleValue();
    }

    private double calculatePercent(long part, long total) {
        return calculatePercent(BigDecimal.valueOf(part), BigDecimal.valueOf(total));
    }

    private double roundToTwoDecimals(double value) {
        return BigDecimal.valueOf(value).setScale(2, RoundingMode.HALF_UP).doubleValue();
    }

    private String getDayOfWeekName(DayOfWeek dow) {
        return switch (dow) {
            case MONDAY -> "Thứ 2";
            case TUESDAY -> "Thứ 3";
            case WEDNESDAY -> "Thứ 4";
            case THURSDAY -> "Thứ 5";
            case FRIDAY -> "Thứ 6";
            case SATURDAY -> "Thứ 7";
            case SUNDAY -> "Chủ Nhật";
        };
    }

    private record BookingCountSummary(long total, long completed, long active, long cancelled) {}
}
