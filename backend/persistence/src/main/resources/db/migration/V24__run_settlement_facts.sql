-- R01: the terminal row and its output facts are one settlement.
--
-- native_outcome used to be varchar(40), which silently capped the native detail a failed turn could
-- keep. The column is evidence, not a status, so the database must not decide that its tail is
-- uninteresting. API display may still truncate; storage may not.
alter table task_run alter column native_outcome type text;

-- The single capacity predicate shared by claim and the occupancy view. It is deliberately partial and
-- non-unique: history may contain overlapping rows, and the index must describe them rather than refuse
-- to build. The predicate is exactly design §3.1:
--   started_at is not null and (state <> 'ENDED' or stopped_at is null)
create index task_run_occupying on task_run (project_id)
    where started_at is not null and (state <> 'ENDED' or stopped_at is null);
