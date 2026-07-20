-- Legacy `.xls` becomes a first-class import source.
--
-- The UI has advertised `.xls` since Фаза 0, but the backend routed only ZIP/OOXML to the Excel
-- parser, so an old-format book fell through to the CSV parser and came back as "не распознаны
-- колонки". It is not an exotic input: Арника publishes its client template ONLY as
-- `ШаблонКлиенты.xls`, and 1С's "Сохранить как" still offers the old format.
--
-- Recording it as XLSX would have avoided this migration and lied in the audit trail about what the
-- master actually uploaded — the one place where the distinction still matters.
ALTER TABLE import_batch DROP CONSTRAINT IF EXISTS import_batch_source_check;
ALTER TABLE import_batch ADD CONSTRAINT import_batch_source_check
    CHECK (source IN ('CSV', 'XLSX', 'XLS', 'VCARD', 'GOOGLE_CONTACTS', 'MANUAL'));

ALTER TABLE imported_visit DROP CONSTRAINT IF EXISTS imported_visit_source_check;
ALTER TABLE imported_visit ADD CONSTRAINT imported_visit_source_check
    CHECK (source IN ('CSV', 'XLSX', 'XLS', 'VCARD', 'GOOGLE_CONTACTS', 'MANUAL'));
