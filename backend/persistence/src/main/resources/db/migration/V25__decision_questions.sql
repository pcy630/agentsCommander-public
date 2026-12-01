-- P01: one native request may carry a complete form, so the question structure is a fact of the row.
--
-- V19 kept a single question plus a flat option list, which is exactly the lossy projection that made a
-- multi-question request unanswerable: the console saw a flattened "questionId:index" option list and the
-- answer had to be reconstructed by guessing. questions stores the native question set as published
-- (id/header/question/options/allowText/isSecret), '[]' meaning "this row predates V25 and has no form".
--
-- Existing rows are not rewritten: a form cannot be invented from a flattened option list, and a guess
-- would be presented to the user as if the agent had asked it.
alter table decision add column questions jsonb not null default '[]'::jsonb;
