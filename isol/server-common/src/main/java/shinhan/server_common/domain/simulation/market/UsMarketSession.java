package shinhan.server_common.domain.simulation.market;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZonedDateTime;
import java.util.Set;

enum UsMarketSession {
    PRE, REGULAR, AFTER, CLOSED, UNKNOWN, UNSUPPORTED;

    // NYSE and NYSE Arca stock and ETF sessions. https://www.nyse.com/trade/hours-calendars
    private static final Set<String> HOLIDAYS = Set.of(
            "2026-01-01", "2026-01-19", "2026-02-16", "2026-04-03", "2026-05-25", "2026-06-19",
            "2026-07-03", "2026-09-07", "2026-11-26", "2026-12-25",
            "2027-01-01", "2027-01-18", "2027-02-15", "2027-03-26", "2027-05-31", "2027-06-18",
            "2027-07-05", "2027-09-06", "2027-11-25", "2027-12-24",
            "2028-01-17", "2028-02-21", "2028-04-14", "2028-05-29", "2028-06-19", "2028-07-04",
            "2028-09-04", "2028-11-23", "2028-12-25");
    private static final Set<String> EARLY_CLOSES = Set.of("2026-11-27", "2026-12-24", "2027-11-26",
            "2028-07-03", "2028-11-24");
    private static final LocalTime PRE_OPEN = LocalTime.of(4, 0);
    private static final LocalTime REGULAR_OPEN = LocalTime.of(9, 30);
    private static final LocalTime REGULAR_CLOSE = LocalTime.of(16, 0);
    private static final LocalTime AFTER_CLOSE = LocalTime.of(20, 0);
    private static final LocalTime EARLY_REGULAR_CLOSE = LocalTime.of(13, 0);
    private static final LocalTime EARLY_AFTER_CLOSE = LocalTime.of(17, 0);

    static UsMarketSession at(ZonedDateTime eastern) {
        LocalDate date = eastern.toLocalDate();
        if (!covered(date)) {
            return UNKNOWN;
        }
        LocalTime time = eastern.toLocalTime();
        if (!tradingDay(date) || time.isBefore(PRE_OPEN)) {
            return CLOSED;
        }
        if (time.isBefore(REGULAR_OPEN)) {
            return PRE;
        }
        if (time.isBefore(regularClose(date))) {
            return REGULAR;
        }
        return time.isBefore(EARLY_CLOSES.contains(date.toString()) ? EARLY_AFTER_CLOSE : AFTER_CLOSE) ? AFTER : CLOSED;
    }

    static LocalDate latestRegularCloseDate(ZonedDateTime eastern) {
        LocalDate date = eastern.toLocalDate();
        if (!covered(date)) {
            return null;
        }
        if (tradingDay(date) && !eastern.toLocalTime().isBefore(regularClose(date))) {
            return date;
        }
        return previousTradingDay(date);
    }

    private static LocalTime regularClose(LocalDate date) {
        return EARLY_CLOSES.contains(date.toString()) ? EARLY_REGULAR_CLOSE : REGULAR_CLOSE;
    }

    static LocalDate previousTradingDay(LocalDate date) {
        LocalDate previous = date.minusDays(1);
        while (covered(previous)) {
            if (tradingDay(previous)) {
                return previous;
            }
            previous = previous.minusDays(1);
        }
        return null;
    }

    private static boolean covered(LocalDate date) {
        return date.getYear() >= 2026 && date.getYear() <= 2028;
    }

    private static boolean tradingDay(LocalDate date) {
        return date.getDayOfWeek() != DayOfWeek.SATURDAY && date.getDayOfWeek() != DayOfWeek.SUNDAY
                && !HOLIDAYS.contains(date.toString());
    }
}
