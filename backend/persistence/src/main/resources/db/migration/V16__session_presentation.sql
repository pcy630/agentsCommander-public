-- Session presentation: the title the first accepted prompt decides, and the server-authoritative
-- instant a session was last used. Both are derived from rows this database really holds; a legacy
-- session with no accepted prompt keeps a null title (the console shows "新会话") and its creation
-- time, because the moment it was opened was never recorded and is not invented here.

-- One implementation of the title rule, shared by the backfill and by submit-time acceptance: collapse
-- whitespace, keep the first 22 characters (Unicode code points, so an emoji is never split) and mark a
-- longer prompt with an ellipsis. A blank prompt has no title.
create function session_title(prompt text) returns text
    language sql immutable
as $$
    select case
        when value.normalized = '' then null
        when char_length(value.normalized) > 22 then left(value.normalized, 22) || '…'
        else value.normalized
    end
    from (select btrim(regexp_replace(coalesce(prompt, ''), '\s+', ' ', 'g')) as normalized) value
$$;

alter table sessions add column title text check (title is null or char_length(title) <= 23);
alter table sessions add column title_source text check (title_source is null or title_source in ('AUTO', 'MANUAL'));
alter table sessions add column last_used_at timestamptz;

-- The earliest accepted prompt titles the session; later prompts never rename it.
update sessions s
set title = (
    select session_title(t.text)
    from tasks t
    where t.actor_id = s.actor_id and t.session_id = s.session_id and session_title(t.text) is not null
    order by t.created_at, t.task_id
    limit 1
);
update sessions set title_source = 'AUTO' where title is not null;

-- The newest accepted prompt is the best evidence of a past use; creation time is the floor.
update sessions s
set last_used_at = greatest(s.created_at,
    coalesce((select max(t.created_at) from tasks t where t.actor_id = s.actor_id and t.session_id = s.session_id), s.created_at));
alter table sessions alter column last_used_at set not null;
alter table sessions alter column last_used_at set default now();

create index sessions_usage_idx on sessions(actor_id, last_used_at desc, created_at desc);
