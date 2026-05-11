-- Sprint 4 — Master tax status (НПД / ИП / ООО) and ИНН
--
-- ЗоЗПП ст.10 + 422-ФЗ требуют, чтобы клиент видел до оплаты, кто оказывает
-- услугу — физ.лицо со статусом самозанятого, ИП или организация. До этой
-- миграции master_profiles не хранил налоговый статус — booking pre-confirm
-- disclosure (commit c88c330) показывал placeholder. Здесь добавляются поля,
-- которые master заполняет в master-signup wizard.
--
-- TaxStatus values:
--   NOT_SET      — мастер ещё не прошёл signup wizard (legacy + новый default)
--   NPD          — самозанятый (Налог на профессиональный доход, 422-ФЗ)
--   IP           — индивидуальный предприниматель
--   OOO          — юридическое лицо (ООО / АО / etc.)
--
-- ИНН stored as VARCHAR(12) (10 символов для юрлица, 12 для физ.лица/ИП).
-- Формат проверяется на бэкенде через checksum-валидатор перед записью.
-- Поле nullable: до прохождения wizard'а master показывается без статуса в
-- каталоге, бронирование заблокировано.
--
-- inn_verified_at — timestamp последней успешной проверки через DaData /
-- npd.nalog.ru. NULL означает, что верификация ещё не выполнена; UI должен
-- показать "ИНН не подтверждён" до подтверждения. Сейчас (MVP) self-declared
-- ИНН достаточно для прохождения wizard'а; реальная верификация добавится
-- отдельным batch'ом, когда подключим DaData / ФНС API.

ALTER TABLE master_profiles
    ADD COLUMN tax_status VARCHAR(16) NOT NULL DEFAULT 'NOT_SET'
        CHECK (tax_status IN ('NOT_SET', 'NPD', 'IP', 'OOO')),
    ADD COLUMN inn VARCHAR(12),
    ADD COLUMN inn_verified_at TIMESTAMPTZ,
    ADD COLUMN tax_status_declared_at TIMESTAMPTZ;

-- Партиальный индекс — мастера с активной налоговой формой ищутся быстро
-- (для модерации и для catalog filtering "только самозанятые / ИП").
CREATE INDEX idx_master_profiles_tax_status_active
    ON master_profiles (tax_status)
    WHERE tax_status != 'NOT_SET';

COMMENT ON COLUMN master_profiles.tax_status IS
    'Tax status declared by master at signup. NOT_SET — wizard not completed.';
COMMENT ON COLUMN master_profiles.inn IS
    '10-digit ИНН for ООО, 12-digit ИНН for физ.лицо/ИП. Self-declared; verified via DaData later.';
COMMENT ON COLUMN master_profiles.inn_verified_at IS
    'Timestamp of last successful ИНН verification (DaData / FНС). NULL = not yet verified.';
COMMENT ON COLUMN master_profiles.tax_status_declared_at IS
    'When master declared their tax status. Once set, change requires admin approval.';
