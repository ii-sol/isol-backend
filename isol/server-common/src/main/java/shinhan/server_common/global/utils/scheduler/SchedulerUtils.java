package shinhan.server_common.global.utils.scheduler;

import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.YearMonth;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.Optional;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
public class SchedulerUtils {
    public static final String SEOUL = "Asia/Seoul";
    private static final LocalTime PAYMENT_TIME = LocalTime.of(13, 0);
    private final Optional<LocalDateTime> cutover;
    private final Clock clock;

    @Autowired
    public SchedulerUtils(@Value("${ISOL_MONTHLY_ALLOWANCE_CUTOVER:}") String cutover) {
        this(cutover, Clock.system(ZoneId.of(SEOUL)));
    }

    public SchedulerUtils(String cutover, Clock clock) {
        this.cutover = cutover.isBlank() ? Optional.empty() : Optional.of(LocalDateTime.parse(cutover));
        this.clock = clock.withZone(ZoneId.of(SEOUL));
    }

    public LocalDateTime now() {
        return LocalDateTime.now(clock);
    }

    public Optional<LocalDateTime> paymentCutover() {
        LocalDateTime now = now();
        return cutover.filter(time -> !now.isBefore(time));
    }

    public boolean isPaymentWindow(LocalDateTime now) {
        return !now.toLocalTime().isBefore(PAYMENT_TIME);
    }

    public boolean isScheduledDay(LocalDate started, LocalDate ending, LocalDate today) {
        long months = monthsBetween(started, today);
        return months > 0 && !today.isAfter(ending) && started.plusMonths(months).equals(today);
    }

    public int monthsBetween(LocalDate started, LocalDate ending) {
        return Math.toIntExact(ChronoUnit.MONTHS.between(YearMonth.from(started), YearMonth.from(ending)));
    }
}
