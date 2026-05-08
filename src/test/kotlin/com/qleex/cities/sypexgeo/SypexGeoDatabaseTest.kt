package com.qleex.cities.sypexgeo

import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class SypexGeoDatabaseTest {

    @TempDir lateinit var tempDir: Path
    private lateinit var registry: SimpleMeterRegistry

    @BeforeEach
    fun setup() {
        registry = SimpleMeterRegistry()
    }

    @AfterEach
    fun tearDown() {
        registry.close()
    }

    private fun newDb(file: Path, props: SypexGeoProperties = SypexGeoProperties(dbPath = file.toString())): SypexGeoDatabase =
        SypexGeoDatabase(props, registry).also { it.load() }

    private fun writeFixture(name: String, bytes: ByteArray): Path {
        val p = tempDir.resolve(name)
        Files.write(p, bytes)
        return p
    }

    @Test
    fun `loads fixture and returns Hit for known IPs`() {
        val file = writeFixture("ok.dat", SypexGeoTestFixture.build())
        val db = newDb(file)
        val status = db.status()
        assertTrue(status.loaded)
        assertEquals(SypexGeoTestFixture.DEFAULT_CITIES.size.toLong(), status.recordCount)

        for ((ip, geonameId) in SypexGeoTestFixture.DEFAULT_CITIES) {
            val result = db.lookup(ip)
            assertTrue(result is SypexGeoDatabase.LookupResult.Hit, "Expected Hit for $ip, got $result")
            assertEquals(geonameId, (result as SypexGeoDatabase.LookupResult.Hit).geonameId, "Wrong id for $ip")
        }
    }

    @Test
    fun `lookup returns ReservedIp for private and loopback addresses`() {
        val file = writeFixture("ok.dat", SypexGeoTestFixture.build())
        val db = newDb(file)
        val reserved = listOf(
            "127.0.0.1",       // loopback
            "10.0.0.1",        // RFC1918 private
            "192.168.1.1",     // RFC1918 private
            "172.16.0.1",      // RFC1918 private
            "172.31.255.255",  // edge of 172.16/12
            "169.254.169.254", // link-local
            "224.0.0.1",       // multicast
            "255.255.255.255", // broadcast
            "0.0.0.0",         // current network
        )
        for (ip in reserved) {
            val result = db.lookup(ip)
            assertEquals(SypexGeoDatabase.LookupResult.ReservedIp, result, "Expected ReservedIp for $ip, got $result")
        }
    }

    @Test
    fun `lookup returns InvalidIp for garbage strings`() {
        val file = writeFixture("ok.dat", SypexGeoTestFixture.build())
        val db = newDb(file)
        for (bad in listOf("", "not-an-ip", "999.999.999.999", "5.16", "5.16.16.16.16")) {
            val result = db.lookup(bad)
            assertTrue(
                result == SypexGeoDatabase.LookupResult.InvalidIp ||
                    result == SypexGeoDatabase.LookupResult.UnsupportedIpv6,
                "Expected InvalidIp/UnsupportedIpv6 for '$bad', got $result",
            )
        }
    }

    @Test
    fun `lookup returns UnsupportedIpv6 for IPv6 addresses`() {
        val file = writeFixture("ok.dat", SypexGeoTestFixture.build())
        val db = newDb(file)
        for (v6 in listOf("::1", "2001:db8::1", "fe80::1")) {
            assertEquals(SypexGeoDatabase.LookupResult.UnsupportedIpv6, db.lookup(v6))
        }
    }

    @Test
    fun `lookup returns Miss for IP outside fixture's first-byte range`() {
        val file = writeFixture("ok.dat", SypexGeoTestFixture.build())
        val db = newDb(file)
        // First byte 100 is unused in DEFAULT_CITIES (5, 78, 95, 185, 213)
        val result = db.lookup("100.50.50.50")
        assertEquals(SypexGeoDatabase.LookupResult.Miss, result)
    }

    @Test
    fun `header validation rejects wrong magic`() {
        val bad = SypexGeoTestFixture.build(magic = "XYZ".toByteArray())
        val file = writeFixture("badmagic.dat", bad)
        val ex = assertThrows(IllegalStateException::class.java) { newDb(file) }
        assertTrue(ex.message!!.contains("magic", ignoreCase = true), "Expected magic-related error, got: ${ex.message}")
    }

    @Test
    fun `header validation rejects wrong type byte`() {
        val bad = SypexGeoTestFixture.build(type = 1.toByte())  // 1 = Country, we require City (2 or 12)
        val file = writeFixture("badtype.dat", bad)
        val ex = assertThrows(IllegalStateException::class.java) { newDb(file) }
        assertTrue(ex.message!!.contains("type", ignoreCase = true))
    }

    @Test
    fun `header validation rejects non-UTF8 charset`() {
        val bad = SypexGeoTestFixture.build(charset = 2.toByte())  // 2 = cp1251
        val file = writeFixture("badcharset.dat", bad)
        val ex = assertThrows(IllegalStateException::class.java) { newDb(file) }
        assertTrue(ex.message!!.contains("charset", ignoreCase = true))
    }

    @Test
    fun `header validation rejects truncated file`() {
        val good = SypexGeoTestFixture.build()
        val truncated = good.copyOfRange(0, 30)  // only 30 bytes — header is 40
        val file = writeFixture("trunc.dat", truncated)
        val ex = assertThrows(IllegalStateException::class.java) { newDb(file) }
        assertNotNull(ex.message)
    }

    @Test
    fun `header validation rejects implausible dbItems`() {
        val bad = SypexGeoTestFixture.buildWithBadDbItems()
        val file = writeFixture("baditems.dat", bad)
        val ex = assertThrows(IllegalStateException::class.java) { newDb(file) }
        assertTrue(ex.message!!.contains("dbItems", ignoreCase = true))
    }

    @Test
    fun `header validation rejects bad city pack first field`() {
        // Override pack so city section's first field isn't 'M:id'
        val bad = SypexGeoTestFixture.build(packOverride = "T:foo c2:bar T:not_id")
        val file = writeFixture("badpack.dat", bad)
        val ex = assertThrows(IllegalStateException::class.java) { newDb(file) }
        assertTrue(
            ex.message!!.contains("pack", ignoreCase = true) ||
                ex.message!!.contains("M:id", ignoreCase = true) ||
                ex.message!!.contains("city pack", ignoreCase = true),
        )
    }

    @Test
    fun `status reports loaded=false before load`() {
        // Construct without calling load() — newDb() shortcut always loads, so do it manually
        val file = writeFixture("ok.dat", SypexGeoTestFixture.build())
        val db = SypexGeoDatabase(SypexGeoProperties(dbPath = file.toString()), registry)
        val status = db.status()
        assertEquals(false, status.loaded)
        assertEquals(0L, status.recordCount)
    }

    @Test
    fun `lookup returns Error when not loaded`() {
        val file = writeFixture("ok.dat", SypexGeoTestFixture.build())
        val db = SypexGeoDatabase(SypexGeoProperties(dbPath = file.toString()), registry)
        // No load() call
        val result = db.lookup("5.16.16.16")
        assertTrue(result is SypexGeoDatabase.LookupResult.Error, "Expected Error, got $result")
    }

    @Test
    fun `metrics emit on lookup outcomes`() {
        val file = writeFixture("ok.dat", SypexGeoTestFixture.build())
        val db = newDb(file)
        db.lookup("5.16.16.16")            // Hit
        db.lookup("100.50.50.50")          // Miss
        db.lookup("127.0.0.1")             // ReservedIp
        db.lookup("not-an-ip")             // InvalidIp
        db.lookup("::1")                   // UnsupportedIpv6

        val counter = registry.find("sypexgeo_lookup_total").counters()
        assertTrue(counter.isNotEmpty(), "lookup counters must be emitted")
        val outcomes = counter.map { it.id.getTag("outcome") }.toSet()
        assertTrue("hit" in outcomes, "expected hit outcome, got $outcomes")
        assertTrue("miss" in outcomes, "expected miss outcome, got $outcomes")
        assertTrue("reserved_ip" in outcomes, "expected reserved_ip outcome, got $outcomes")
        assertTrue("invalid_ip" in outcomes, "expected invalid_ip outcome, got $outcomes")
        assertTrue("unsupported_ipv6" in outcomes, "expected unsupported_ipv6 outcome, got $outcomes")
    }

    @Test
    fun `gauges register sypexgeo_db metrics`() {
        val file = writeFixture("ok.dat", SypexGeoTestFixture.build())
        newDb(file)
        assertNotNull(registry.find("sypexgeo_db_loaded").gauge())
        assertNotNull(registry.find("sypexgeo_db_records").gauge())
        assertNotNull(registry.find("sypexgeo_db_age_seconds").gauge())
        assertNotNull(registry.find("sypexgeo_lookup_duration_seconds").timer())
    }
}
