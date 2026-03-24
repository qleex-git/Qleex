package com.qleex.consent.repository

import com.qleex.consent.entity.ConsentPreferences
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Query
import java.util.UUID

interface ConsentPreferencesRepository : JpaRepository<ConsentPreferences, UUID> {

    @Query("SELECT c FROM ConsentPreferences c WHERE c.userId = :userId")
    fun findCanonicalByUserId(userId: UUID): ConsentPreferences?

    @Query("SELECT c FROM ConsentPreferences c WHERE c.deviceId = :deviceId AND c.userId IS NULL")
    fun findAnonymousByDeviceId(deviceId: String): ConsentPreferences?
}
