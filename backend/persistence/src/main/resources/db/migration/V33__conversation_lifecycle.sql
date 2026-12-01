-- Conversation management (2026-10-29): user-operation ordering and a recoverable recycle bin.
--
-- last_used_at is not updated_at. updated_at moves on background writes (native session refs, catalog
-- bookkeeping, retitles), which would reorder the list without a user action. This column moves only when
-- the server records an explicit open, an accepted new message or a first-accepted decision; a replayed
-- key or a SENDING repeat does not move it.
--
-- deleted_at is not archived either: archived means a legacy read-only snapshot, while a trashed
-- conversation keeps every message, run, decision and uploaded file and can be restored.
alter table conversation add column last_used_at timestamptz;
alter table conversation add column deleted_at timestamptz;

-- Historical rows have no recorded click/open time. updated_at (which every historical write touched) is
-- the closest durable approximation; the backfill does not claim to recover a lost click time.
update conversation set last_used_at = coalesce(updated_at, created_at);
alter table conversation alter column last_used_at set default clock_timestamp();
alter table conversation alter column last_used_at set not null;

-- The active list is (last_used_at, created_at, conversation_id) descending; the tie-breakers make two
-- rows written in one transaction deterministic. The partial predicate keeps trashed rows out of it.
create index conversation_project_recent
    on conversation (project_id, last_used_at desc, created_at desc, conversation_id)
    where deleted_at is null;

-- The recycle-bucket list is newest deletion first; it never shares the active index.
create index conversation_project_trash
    on conversation (project_id, deleted_at desc, conversation_id)
    where deleted_at is not null;
