-- Repair conversation ordering after open/touch and decision-answer writes polluted it.
--
-- The only user operation that may order the rail is the first acceptance of a new message. The
-- task_run row is the admission receipt written by that transaction; its created_at is the durable
-- server-side receipt. Opening a conversation, answering a decision, polling and background output are
-- not message acceptance and must not contribute a time.
--
-- Deliberately do not use message.created_at here: imported/legacy message rows may carry a creation
-- time that is not an admission event. A conversation with no accepted task_run falls back to its own
-- creation time, which is also what a new empty conversation uses. The task_run timestamp is the
-- transaction-start approximation; this migration does not claim it is the exact commit clock.
update conversation c
set last_used_at = coalesce(
    (select max(t.created_at) from task_run t where t.conversation_id = c.conversation_id),
    c.created_at
);
