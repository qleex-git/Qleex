package com.qleex.integration

import com.qleex.auth.AccountContext
import com.qleex.clientnotes.StubClaimService
import com.qleex.masters.dto.UpsertMasterProfileDto
import com.qleex.users.entity.User
import com.qleex.users.entity.UserAuthIdentity
import com.qleex.users.enums.AuthProvider
import com.qleex.users.enums.ContactKind
import com.qleex.users.enums.Role
import com.qleex.users.repository.UserAuthIdentityRepository
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import java.util.UUID

/**
 * T2.4 — exercises StubClaimService against real Postgres: the stub-by-phone finder, the
 * phone-ownership authorization, the read-only preview, and the full repoint+tombstone of a claim.
 * Rows seeded via the repositories + raw JDBC (mirrors ClientMergeIntegrationTest).
 */
class StubClaimIntegrationTest : AbstractIntegrationTest() {

    @Autowired lateinit var stubClaimService: StubClaimService
    @Autowired lateinit var userAuthIdentityRepository: UserAuthIdentityRepository

    private fun sql(s: String) = dataSource.connection.use { it.createStatement().execute(s) }
    private fun queryString(s: String): String? = dataSource.connection.use { c ->
        c.createStatement().executeQuery(s).use { rs -> if (rs.next()) rs.getString(1) else null }
    }
    private fun count(s: String): Long = dataSource.connection.use { c ->
        c.createStatement().executeQuery(s).use { rs -> rs.next(); rs.getLong(1) }
    }

    private fun phoneStub(masterId: UUID, phone: String, name: String) = userRepository.save(
        User(role = Role.CLIENT, name = name).apply {
            contactKind = ContactKind.STUB
            createdByMasterId = masterId
            stubPhoneE164 = phone
        },
    )

    private fun survivorWithPhone(phone: String): User {
        val survivor = userRepository.save(User(role = Role.CLIENT, accountContext = AccountContext.CLIENT))
        userAuthIdentityRepository.save(
            UserAuthIdentity(
                user = survivor, provider = AuthProvider.PHONE, providerUserId = phone,
                verified = true, accountContext = AccountContext.CLIENT,
            ),
        )
        return survivor
    }

    @Test
    fun `claimByPhone repoints the stub's rows to the survivor and tombstones the stub`() {
        val setup = setupMasterWithSchedule()
        val phone = "+79991230000"
        val stub = phoneStub(setup.masterId, phone, "Аня")
        val survivor = survivorWithPhone(phone)
        // A client_id row on the stub (proxy for a master-created booking) that must move on claim.
        sql("INSERT INTO client_notes (master_id, client_id, note) VALUES ('${setup.masterId}','${stub.id}','со стуба')")

        // Preview (read-only) sees the name before the claim.
        val preview = stubClaimService.findClaimablePreview(phone)
        assertEquals("Аня", preview?.name)

        val merged = stubClaimService.claimByPhone(survivor, phone)

        assertEquals(1, merged)
        // Tombstone points at the survivor; the client_id row moved.
        assertEquals(survivor.id.toString(), queryString("SELECT merged_into_user_id FROM users WHERE id='${stub.id}'"))
        assertEquals(1L, count("SELECT COUNT(*) FROM client_notes WHERE client_id='${survivor.id}'"))
        assertEquals(0L, count("SELECT COUNT(*) FROM client_notes WHERE client_id='${stub.id}'"))
    }

    private fun secondMaster(name: String): UUID {
        val u = userRepository.save(User(role = Role.MASTER, accountContext = AccountContext.MASTER))
        masterProfileService.createProfile(
            u,
            UpsertMasterProfileDto(displayName = name, city = "Moscow", timezone = "Europe/Moscow"),
        )
        return masterProfileRepository.findByUserId(u.id!!)!!.id!!
    }

    @Test
    fun `claimByPhone merges stubs from multiple masters for the same number`() {
        val a = setupMasterWithSchedule()
        val secondMasterId = secondMaster("Второй Мастер")
        val phone = "+79991239999"
        val stubA = phoneStub(a.masterId, phone, "Аня")
        val stubB = phoneStub(secondMasterId, phone, "Аня")
        val survivor = survivorWithPhone(phone)

        val merged = stubClaimService.claimByPhone(survivor, phone)

        assertEquals(2, merged)
        assertEquals(survivor.id.toString(), queryString("SELECT merged_into_user_id FROM users WHERE id='${stubA.id}'"))
        assertEquals(survivor.id.toString(), queryString("SELECT merged_into_user_id FROM users WHERE id='${stubB.id}'"))
    }

    @Test
    fun `claimByPhone is a no-op when the survivor does not own the supplied number`() {
        val setup = setupMasterWithSchedule()
        val stub = phoneStub(setup.masterId, "+79990000000", "Чужой")
        val survivor = survivorWithPhone("+79991230000") // owns a DIFFERENT number

        val merged = stubClaimService.claimByPhone(survivor, "+79990000000")

        assertEquals(0, merged)
        // Stub untouched.
        assertNull(queryString("SELECT merged_into_user_id FROM users WHERE id='${stub.id}'"))
    }
}
