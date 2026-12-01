-- D02: the import's provider selection is a stored fact, not process memory.
--
-- Both columns stay nullable because rows written before this migration have no recorded choice;
-- such an operation fails visibly with MISSING_IMPORT_SELECTION once its clone has finished and the
-- user supplies the selection through one correction. New operations always write both values
-- (requested_name may itself be null when the form left the name to the repository).
alter table import_operation
    add column requested_name text,
    add column requested_provider_id text;
