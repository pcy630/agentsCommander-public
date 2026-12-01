-- First-send execution lock (production issue 2) and context-scoped capability observation.
--
-- Forward-only and additive: the previous jar keeps running against this schema, because every column
-- below is nullable or has a default, and the widened catalog key still answers the old provider-only
-- read through the empty context key. Rollback is a jar swap, not a schema downgrade.

-- The rule version of a conversation.
-- LEGACY  = created before this lock existed; keeps the old "next turn" semantics and is never locked.
-- EDITABLE= created after it; model and thinking effort may change until the first message is accepted.
-- LOCKED  = the first accepted message froze them for the whole conversation.
alter table conversation add column execution_state varchar(10) not null default 'LEGACY';
alter table conversation add constraint conversation_execution_state_vocabulary
    check (execution_state in ('LEGACY', 'EDITABLE', 'LOCKED'));
-- Existing rows keep LEGACY from the first default; only rows created from now on start editable.
alter table conversation alter column execution_state set default 'EDITABLE';

-- The version a submit edited against. It is bumped by every execution change and by the lock itself,
-- so a second tab that saved against an older revision is refused instead of freezing unseen choices.
alter table conversation add column execution_revision bigint not null default 0;
alter table conversation add column execution_locked_at timestamptz;
alter table conversation add column execution_locked_by_run_id uuid;

-- What the native side actually answered for a run, beside the requested frozen selection. Null means
-- "the run never reached a session receipt"; it is evidence, never a second source of user intent.
alter table task_run add column applied_selection jsonb;

-- Capability observation is now per CLI context, not per provider: two projects can run different
-- accounts, directories or CLI configurations, and a model-switch observation belongs to one model only.
-- The empty context key is the deployment-wide answer the pre-V29 console read; existing rows become it.
alter table provider_model_catalog add column context_key varchar(300) not null default '';
alter table provider_model_catalog drop constraint provider_model_catalog_pkey;
alter table provider_model_catalog add constraint provider_model_catalog_pkey
    primary key (provider_id, context_key);
