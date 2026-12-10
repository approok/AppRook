-- B3 baseline: the same synthetic e-Defter lines in one PostgreSQL table.
DROP TABLE IF EXISTS journal;
CREATE UNLOGGED TABLE journal (
    customer  integer  NOT NULL,
    entry_no  bigint   NOT NULL,
    line_no   smallint NOT NULL,
    entry_date date    NOT NULL,
    account   text     NOT NULL,
    debit     bigint   NOT NULL,
    credit    bigint   NOT NULL
);
