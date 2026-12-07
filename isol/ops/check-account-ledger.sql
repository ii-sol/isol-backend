SET TRANSACTION ISOLATION LEVEL REPEATABLE READ;
START TRANSACTION WITH CONSISTENT SNAPSHOT, READ ONLY;

SELECT COUNT(*) AS account_count,
       COALESCE(SUM(balance), 0) AS total_balance_won,
       COUNT(CASE WHEN balance IS NULL OR balance < 0 THEN 1 END) AS invalid_balances
FROM account;

SELECT COUNT(*) AS duplicate_spending_account_owners
FROM (
    SELECT user_sn, status
    FROM account
    WHERE status IN (1, 3)
    GROUP BY user_sn, status
    HAVING COUNT(*) > 1
) AS duplicate_owners;

SELECT COUNT(*) AS history_count, MAX(id) AS last_history_id
FROM account_history;

SELECT COUNT(*) AS entries_without_account
FROM isol_account_transfer_entry AS e
LEFT JOIN account AS a ON a.id = e.account_id
WHERE a.id IS NULL;

SELECT COUNT(*) AS invalid_receipts
FROM isol_account_transfer AS t
LEFT JOIN (
    SELECT transfer_id,
           COUNT(*) AS entry_count,
           MIN(amount_delta_won) AS debit,
           MAX(amount_delta_won) AS credit,
           MAX(CASE WHEN amount_delta_won < 0 THEN balance_after_won END) AS sender_balance
    FROM isol_account_transfer_entry
    GROUP BY transfer_id
) AS e ON e.transfer_id = t.id
WHERE t.created_at IS NULL OR t.amount_won IS NULL OR t.amount_won <= 0
   OR t.operation NOT IN ('TRANSFER', 'PAYOUT', 'LOAN_FUNDS', 'LOAN_REPAYMENT')
   OR (t.sender_balance_won IS NULL AND (t.operation <> 'LOAN_REPAYMENT' OR e.entry_count IS NOT NULL))
   OR (t.sender_balance_won IS NOT NULL AND (
       COALESCE(e.entry_count, 0) <> 2
       OR e.debit <> -CAST(t.amount_won AS SIGNED)
       OR e.credit <> t.amount_won
       OR NOT (e.sender_balance <=> t.sender_balance_won)
   ));

COMMIT;
