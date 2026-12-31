package com.emcc.admin.app.util;

import com.emcc.admin.app.model.Member;
import com.emcc.admin.app.model.Payment;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.Collection;
import java.util.List;

/**
 * Single source of truth for "does this member owe dues for this month" —
 * used by the Dashboard, Payments, and Reports pages so the answer is
 * consistent everywhere instead of each page guessing independently from
 * raw Payment rows.
 */
public final class DuesCalculator {

    public enum Status { PAID, UNDERPAID, MISSING, NOT_DUE, NO_DUES_SET }

    private DuesCalculator() {}

    public static BigDecimal parseAmount(String s) {
        if (s == null || s.isBlank()) return BigDecimal.ZERO;
        try {
            return new BigDecimal(s.replace("$", "").replace(",", "").trim());
        } catch (NumberFormatException e) {
            return BigDecimal.ZERO;
        }
    }

    public static BigDecimal duesFor(Member member) {
        return parseAmount(member.getMonthlyDues());
    }

    /** True once the member has joined and the given month is not in the future. */
    public static boolean isActive(Member member, int year, int month, LocalDate today) {
        YearMonth target = YearMonth.of(year, month);
        if (target.isAfter(YearMonth.from(today))) return false;
        LocalDate joined = parseDate(member.getCreatedDate());
        return joined == null || !joined.isAfter(target.atEndOfMonth());
    }

    public static boolean hasActiveMonthInScope(Member member, int year, Collection<Integer> months, LocalDate today) {
        for (int m : months) {
            if (isActive(member, year, m, today)) return true;
        }
        return false;
    }

    public static BigDecimal amountPaid(Member member, List<Payment> payments, int year, int month) {
        BigDecimal total = BigDecimal.ZERO;
        for (Payment p : payments) {
            if (!"Completed".equalsIgnoreCase(p.getStatus())) continue;
            if (!matches(member, p)) continue;
            LocalDate d = parseDate(p.getDate());
            if (d == null || d.getYear() != year || d.getMonthValue() != month) continue;
            total = total.add(parseAmount(p.getAmount()));
        }
        return total;
    }

    /**
     * How much of the given month's dues is covered. Every completed payment made in
     * the year goes into one pool, which is applied to the member's due months in
     * order (January first). So a $62 payment in February covers January and February,
     * and a $372 payment in January covers each month of the year as it comes due.
     * Months in the future are not due yet, so prepaid money waits for them.
     */
    public static BigDecimal amountCovered(Member member, List<Payment> payments, int year, int month, LocalDate today) {
        BigDecimal dues = duesFor(member);
        if (dues.signum() <= 0 || !isActive(member, year, month, today)) return BigDecimal.ZERO;
        BigDecimal pool = BigDecimal.ZERO;
        for (int k = 1; k <= 12; k++) pool = pool.add(amountPaid(member, payments, year, k));
        for (int k = 1; k <= 12; k++) {
            if (!isActive(member, year, k, today)) continue;
            BigDecimal applied = pool.min(dues);
            if (k == month) return applied;
            pool = pool.subtract(applied);
        }
        return BigDecimal.ZERO;
    }

    /** Dues still owed for the given month after applying the year's payments in order. */
    public static BigDecimal amountOwed(Member member, List<Payment> payments, int year, int month, LocalDate today) {
        if (!isActive(member, year, month, today)) return BigDecimal.ZERO;
        return duesFor(member).subtract(amountCovered(member, payments, year, month, today)).max(BigDecimal.ZERO);
    }

    public static Status statusFor(Member member, List<Payment> payments, int year, int month, LocalDate today) {
        if (!isActive(member, year, month, today)) return Status.NOT_DUE;
        BigDecimal dues = duesFor(member);
        if (dues.signum() <= 0) return Status.NO_DUES_SET;
        BigDecimal covered = amountCovered(member, payments, year, month, today);
        if (covered.compareTo(dues) >= 0) return Status.PAID;
        if (covered.signum() > 0) return Status.UNDERPAID;
        return Status.MISSING;
    }

    /** True if the member made at least one completed payment within the given months. */
    public static boolean hasPaidInScope(Member member, List<Payment> payments, int year, Collection<Integer> months) {
        for (Payment p : payments) {
            if (!"Completed".equalsIgnoreCase(p.getStatus())) continue;
            if (!matches(member, p)) continue;
            LocalDate d = parseDate(p.getDate());
            if (d != null && d.getYear() == year && months.contains(d.getMonthValue())) return true;
        }
        return false;
    }

    private static boolean matches(Member member, Payment p) {
        String memberId = member.getMembershipId();
        if (memberId != null && !memberId.isEmpty() && memberId.equals(p.getMemberId())) return true;
        String name = member.getName();
        return name != null && !name.isEmpty() && name.equals(p.getMemberName());
    }

    private static LocalDate parseDate(String s) {
        if (s == null || s.isBlank()) return null;
        try {
            return LocalDate.parse(s);
        } catch (Exception e) {
            return null;
        }
    }
}
