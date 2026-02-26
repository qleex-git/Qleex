-- B2: Performance indexes for slot generation, schedulers, and service lookup

-- Covers BookingRepository.findNonCancelledForMasterOnDay (slot generation)
CREATE INDEX IF NOT EXISTS idx_bookings_master_starts_status
    ON bookings(master_id, starts_at) WHERE status != 'CANCELLED';

-- Covers MasterScheduleRepository.findAllByMasterIdAndDayOfWeek
CREATE INDEX IF NOT EXISTS idx_master_schedules_master_day
    ON master_schedules(master_id, day_of_week);

-- Covers AutoNoShowScheduler.findByStatusAndEndsAtBefore
CREATE INDEX IF NOT EXISTS idx_bookings_status_ends
    ON bookings(status, ends_at) WHERE status = 'CONFIRMED';

-- Covers MasterServiceRepository.findByIdAndMasterId / findAllByMasterIdAndIsActiveTrue
CREATE INDEX IF NOT EXISTS idx_master_services_master_active
    ON master_services(master_id, is_active) WHERE is_active = true;
