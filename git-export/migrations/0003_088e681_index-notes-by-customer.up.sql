-- Commit:  088e68194ad6e1964682ba5aa8e6a13bba4cfc3a60212d07d160a56c2c99120b
-- Parent:  6527e5bb177e4c315e8d3fb171467985d3b5708ad5afa0dea984d49733fe906b
-- Author:  bob
-- Date:    2026-12-18T10:14:34.740363Z
-- Message: Index notes by customer

CREATE INDEX notes_customer_idx ON sales.notes (customer_id);
