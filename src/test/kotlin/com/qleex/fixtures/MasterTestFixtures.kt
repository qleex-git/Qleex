package com.qleex.fixtures

import com.qleex.masters.entity.MasterProfile
import com.qleex.masters.entity.MasterService
import com.qleex.testUser
import com.qleex.users.enums.Role
import java.util.UUID

object MasterTestFixtures {
    val DEFAULT_MASTER_ID: UUID = UUID.fromString("00000000-0000-0000-0000-000000000010")
    val DEFAULT_SERVICE_ID: UUID = UUID.fromString("00000000-0000-0000-0000-000000000020")

    fun masterProfile(
        user: com.qleex.users.entity.User = testUser(role = Role.MASTER, id = UUID.fromString("00000000-0000-0000-0000-000000000002")),
        displayName: String = "Master",
        city: String = "Moscow",
        timezone: String = "Europe/Moscow",
        id: UUID = DEFAULT_MASTER_ID,
    ): MasterProfile {
        val profile = MasterProfile(user = user, displayName = displayName, city = city, timezone = timezone)
        TestIdHelper.setId(profile, id)
        // V41 — catalog gate hides masters with NOT_SET. Default fixtures set
        // taxStatus = NPD so existing tests against MasterCatalogService.getBySlug
        // / getMasterProfile / listMasters keep passing without per-test overrides.
        // Tests that specifically exercise the NOT_SET gate override this back.
        profile.taxStatus = com.qleex.masters.enums.TaxStatus.NPD
        return profile
    }

    fun masterService(
        master: MasterProfile = masterProfile(),
        name: String = "Haircut",
        priceKopecks: Long = 200_000L,
        durationMinutes: Int = 60,
        id: UUID = DEFAULT_SERVICE_ID,
    ): MasterService {
        val ms = MasterService(master = master, name = name, priceKopecks = priceKopecks, durationMinutes = durationMinutes)
        TestIdHelper.setId(ms, id)
        return ms
    }
}
