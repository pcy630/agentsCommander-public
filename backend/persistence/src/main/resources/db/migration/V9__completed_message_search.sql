-- Completed-message search projection: derived, bounded data for authorized full-text search.
-- V9 never backfills pre-upgrade history: search coverage starts at "fully indexed messages since upgrade".

CREATE TABLE completed_messages (
    actor_id uuid NOT NULL,
    session_id uuid NOT NULL,
    task_id uuid NOT NULL,
    runtime_id uuid NOT NULL,
    runtime_epoch bigint NOT NULL,
    message_id varchar(200) NOT NULL,
    stream varchar(16) NOT NULL,
    first_seq bigint NOT NULL,
    last_seq bigint NOT NULL,
    completed_seq bigint,
    text text,
    text_bytes bigint NOT NULL DEFAULT 0 CHECK (text_bytes >= 0 AND text_bytes <= 1048576),
    status varchar(19) NOT NULL CHECK (status IN ('BUILDING','AWAITING_SETTLEMENT','COMPLETE','GAP','TOO_LARGE','INCOMPLETE')),
    CONSTRAINT completed_messages_identity UNIQUE NULLS NOT DISTINCT (actor_id, session_id, task_id, runtime_id, runtime_epoch, message_id, stream)
);

-- Search reads only COMPLETE rows in completion order inside one owned session.
CREATE INDEX completed_messages_completed_seq ON completed_messages (actor_id, session_id, completed_seq) WHERE status = 'COMPLETE';

-- Global bounded capacity: metadata rows count; text budget counts UTF-8 bytes.
CREATE TABLE projection_clock (
    singleton boolean NOT NULL PRIMARY KEY CHECK (singleton),
    message_count bigint NOT NULL DEFAULT 0 CHECK (message_count >= 0 AND message_count <= 10000),
    text_bytes bigint NOT NULL DEFAULT 0 CHECK (text_bytes >= 0 AND text_bytes <= 67108864)
);
INSERT INTO projection_clock(singleton) VALUES (true);

-- Capacity exhaustion marks the finite task row instead of creating unbounded status rows.
ALTER TABLE tasks ADD COLUMN search_gap boolean NOT NULL DEFAULT false;
