-- T5-1: Booking safety nets — extend recurring cancellation_reason CHECK
ALTER TABLE recurring_bookings DROP CONSTRAINT IF EXISTS recurring_bookings_cancellation_reason_check;
ALTER TABLE recurring_bookings ADD CONSTRAINT recurring_bookings_cancellation_reason_check
    CHECK (cancellation_reason IN (
        'CLIENT_REQUEST','MASTER_REQUEST','MASTER_INACTIVE','SERVICE_INACTIVE',
        'NO_SHOW_POLICY','NATURAL_EXPIRY','UNGENERATABLE','SCHEDULE_CHANGED'
    ));
