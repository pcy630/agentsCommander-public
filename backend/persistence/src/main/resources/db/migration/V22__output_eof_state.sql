-- T4.5: an end-of-stream fact has three states, not a boolean.
--
-- V19 stored `output_clean_eof` as a *gap source* with inverted polarity: true meant "no clean EOF was
-- proven". That erasure made "the stream broke" and "nobody observed the end" the same value, so a run
-- whose driver was shut down deliberately looked exactly like one whose pipe broke. The three states are
-- now stored as the fact itself, and the derived verdict keeps its own column.

alter table task_run add column output_eof_state text not null default 'UNKNOWN';

-- Only a settled row ever had the fact written. For those, the old polarity is recoverable: a stored
-- true was a gap source (T4.5 calls that TRUNCATED), a stored false was a proven clean end.
update task_run set output_eof_state = case when output_clean_eof then 'TRUNCATED' else 'CLEAN' end
 where state = 'ENDED';

alter table task_run drop constraint task_run_gap_source;

alter table task_run add constraint task_run_eof_state_vocabulary
    check (output_eof_state in ('CLEAN', 'TRUNCATED', 'UNKNOWN'));

-- GAP (output_complete = false) may only be caused by the three named facts; after T4.5 the EOF fact
-- contributes whenever it is anything but CLEAN.
alter table task_run add constraint task_run_gap_source
    check (output_complete or output_truncated or output_eof_state <> 'CLEAN'
           or output_dropped_frames > 0);

alter table task_run drop column output_clean_eof;
