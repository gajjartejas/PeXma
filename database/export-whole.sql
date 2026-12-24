-- Prepares a copy of a ledger for an export: it becomes a ledger that has never synced, so it can be restored anywhere.
-- Both apps run this on the copy, never on the ledger itself. The one who runs it adds the transaction.

UPDATE sync_change SET origin = NULL;

DELETE FROM sync_state WHERE key <> 'applying';

UPDATE sync_state SET value = '0' WHERE key = 'applying';
