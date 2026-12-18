-- Commit:  6527e5bb177e4c315e8d3fb171467985d3b5708ad5afa0dea984d49733fe906b
-- Parent:  6bbb81872b670f09cc50528ccfb62140c07081362eb135212b05aca1245e2e2e
-- Author:  bob
-- Date:    2026-12-18T10:14:34.657127Z
-- Message: Add customer notes

-- WARNING: Running this script drops table sales.notes together with all its data (8192 bytes).

ALTER TABLE sales.notes DROP CONSTRAINT notes_customer_id_fkey;
DROP TABLE sales.notes;
