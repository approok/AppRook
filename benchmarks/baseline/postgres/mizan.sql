-- Trial balance (mizan) per customer at three account levels: 120 / 120.01 / 120.01.0042.
-- Output columns match the AppRook driver: customer,account,debit,credit.
WITH leaf AS (
    SELECT customer, account, sum(debit) AS d, sum(credit) AS c
    FROM journal
    GROUP BY customer, account
)
SELECT customer, lvl AS account, sum(d) AS debit, sum(c) AS credit
FROM (
    SELECT customer, account AS lvl, d, c FROM leaf
    UNION ALL
    SELECT customer, split_part(account, '.', 1), d, c FROM leaf
    UNION ALL
    SELECT customer, split_part(account, '.', 1) || '.' || split_part(account, '.', 2), d, c FROM leaf
) levels
GROUP BY customer, lvl
