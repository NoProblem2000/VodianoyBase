-- Commit:  a13c4c6afc73f4a3a484ea2dd2af11a3c373a69941a106b9d09caa56321ae41e
-- Parent:  088e68194ad6e1964682ba5aa8e6a13bba4cfc3a60212d07d160a56c2c99120b
-- Author:  alice
-- Date:    2026-12-18T10:15:49.779144Z
-- Message: Index ledger by account (zero-downtime)

-- UP SQL. Without -- pgvc:step everything runs in one transaction together with the commit.
-- If any statement fails, nothing is applied.

-- pgvc:step
CREATE INDEX CONCURRENTLY ledger_account_idx ON billing.ledger (account);
-- pgvc:step
