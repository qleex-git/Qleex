package com.qleex.integration

import com.qleex.clientnotes.importing.repository.ImportDedupRepository
import com.qleex.users.entity.User
import com.qleex.users.entity.UserAuthIdentity
import com.qleex.users.enums.AuthProvider
import com.qleex.users.enums.ContactKind
import com.qleex.users.enums.Role
import com.qleex.users.repository.UserAuthIdentityRepository
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import java.util.UUID

/**
 * T1.2 — validates the native import-dedup SQL against real PG: both UNION branches (PHONE identity +
 * stub_phone_e164) match, and the query is strictly scoped to THIS master (a stranger's phone is not
 * returned). Also exercises the String/UUID column mapping the service relies on.
 */
class ClientImportDedupIntegrationTest : AbstractIntegrationTest() {

    @Autowired lateinit var importDedupRepository: ImportDedupRepository
    @Autowired lateinit var userAuthIdentityRepository: UserAuthIdentityRepository

    @Test
    fun `findExistingClientPhones returns only this master's clients, via identity and stub_phone`() {
        val setup = setupMasterWithSchedule()
        val masterId = setup.masterId

        // (1) the master's stub with a PHONE identity → matches via the identity branch.
        val viaIdentity = userRepository.save(
            User(role = Role.CLIENT, name = "Мой Идентити").apply {
                contactKind = ContactKind.STUB
                createdByMasterId = masterId
            },
        )
        userAuthIdentityRepository.save(
            UserAuthIdentity(user = viaIdentity, provider = AuthProvider.PHONE, providerUserId = "+79001112233"),
        )

        // (2) the master's stub carrying a stub_phone_e164 → matches via the stub-phone branch.
        val viaStubPhone = userRepository.save(
            User(role = Role.CLIENT, name = "Мой СтабТел").apply {
                contactKind = ContactKind.STUB
                createdByMasterId = masterId
                stubPhoneE164 = "+79005554433"
            },
        )

        // (3) a stranger with the same kind of phone identity but NO relationship → must NOT match.
        val stranger = userRepository.save(User(role = Role.CLIENT, name = "Чужой"))
        userAuthIdentityRepository.save(
            UserAuthIdentity(user = stranger, provider = AuthProvider.PHONE, providerUserId = "+79009998877"),
        )

        val phones = listOf("+79001112233", "+79005554433", "+79009998877")
        val result = importDedupRepository.findExistingClientPhones(masterId, phones)
            .associate { (it[0] as String) to (it[1] as UUID) }

        assertEquals(setOf("+79001112233", "+79005554433"), result.keys, "only the master's own clients")
        assertEquals(viaIdentity.id, result["+79001112233"])
        assertEquals(viaStubPhone.id, result["+79005554433"])
    }

    @Test
    fun `findExistingClientNames matches this master's clients case-insensitively, excludes strangers`() {
        val setup = setupMasterWithSchedule()
        val masterId = setup.masterId
        userRepository.save(
            User(role = Role.CLIENT, name = "Анна").apply { contactKind = ContactKind.STUB; createdByMasterId = masterId },
        )
        userRepository.save(User(role = Role.CLIENT, name = "Борис")) // a stranger, NOT this master's

        val matched = importDedupRepository.findExistingClientNames(masterId, listOf("анна", "борис"))

        assertEquals(listOf("анна"), matched) // master's «Анна» matched (case-insensitive); stranger «Борис» excluded
    }
}
