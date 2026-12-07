package shinhan.server_common.domain.activity;

import java.time.LocalDate;

final class SavingsGoalModels {
    private SavingsGoalModels() {}

    enum Choice { BUY_NOW, WAIT, FIND_ALTERNATIVE }

    record Draft(String title, int targetWon, int savedWon, int weeklyWon, LocalDate targetDate, boolean shared) {}
    record Goal(String id, String title, int targetWon, int savedWon, int weeklyWon, String targetDate,
                boolean shared, int version, boolean archived) {}
    record Decision(String id, Choice choice, int priceWon, String reason, String createdAt) {}
}
