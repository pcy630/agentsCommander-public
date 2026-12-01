-- D04: one archived attachment row is a reference, not the artifact itself.
--
-- The legacy platform could hand the same artifact to two runs. V23 keyed the table by attachment_id
-- alone, so the second reference collided and the whole bundle was refused. attachment_id stays the
-- original artifact identity and run_id says which historical run referenced it; only the primary key
-- changes. No id is rewritten, no column type changes, and no physical copy is implied: existing rows
-- keep their values and remain unique under the wider key.
alter table archive_attachment drop constraint archive_attachment_pkey;

alter table archive_attachment
    add constraint archive_attachment_pkey primary key (run_id, attachment_id);
