package app.drivr.offline

import app.drivr.places.LatLng
import java.io.File
import java.sql.Connection
import java.sql.DriverManager
import java.util.zip.GZIPInputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test

/** SQLite via JDBC, so the phone's search code runs unchanged in a unit test. */
class JdbcSql(private val c: Connection) : Sql {
  override fun exec(sql: String) { c.createStatement().use { it.execute(sql) } }
  override fun prepare(sql: String): (Array<Any?>) -> Long {
    val st = c.prepareStatement(sql)
    return { args ->
      args.forEachIndexed { i, a -> st.setObject(i + 1, a) }
      st.executeUpdate()
      c.createStatement().use { s -> s.executeQuery("SELECT last_insert_rowid()").use { it.next(); it.getLong(1) } }
    }
  }
  override fun <T> query(sql: String, args: Array<Any?>, row: (Sql.Row) -> T): List<T> =
      c.prepareStatement(sql).use { st ->
        args.forEachIndexed { i, a -> st.setObject(i + 1, a) }
        st.executeQuery().use { rs ->
          val r = object : Sql.Row {
            override fun str(i: Int) = rs.getString(i + 1)
            override fun long(i: Int) = rs.getLong(i + 1)
            override fun dbl(i: Int) = rs.getDouble(i + 1)
            override fun blob(i: Int): ByteArray? = rs.getBytes(i + 1)
          }
          buildList { while (rs.next()) add(row(r)) }
        }
      }
  override fun <T> transaction(block: () -> T): T {
    if (!c.autoCommit) return block()
    c.autoCommit = false
    try { return block().also { c.commit() } } catch (e: Throwable) { c.rollback(); throw e } finally { c.autoCommit = true }
  }
  override fun close() = c.close()
}

/**
 * Real OpenFreeMap z14 tiles around Baarn (9 tiles, 2026-11 build) → search index → searches a
 * driver would type, with the network gone.
 */
class OfflineSearchTest {
  companion object {
    lateinit var db: JdbcSql
    lateinit var search: OfflineSearch
    var names = 0L
    var addresses = 0L
    val baarn = LatLng(52.2115, 5.2875)

    private fun tiles(): List<Triple<Int, Int, ByteArray>> {
      val dir = File(OfflineSearchTest::class.java.getResource("/offline/baarn")!!.toURI())
      return dir.listFiles()!!.sorted().map { f ->
        val (x, y) = f.name.removeSuffix(".pbf.gz").split('_').map(String::toInt)
        Triple(x, y, GZIPInputStream(f.inputStream()).readBytes())
      }
    }

    @BeforeClass @JvmStatic
    fun build() {
      val file = File("build/offline-search-test.db").apply { delete() }
      db = JdbcSql(DriverManager.getConnection("jdbc:sqlite:${file.path}"))
      val b = SearchIndexBuilder(db)
      val t = tiles()
      val started = System.nanoTime()
      t.forEach { (x, y, data) -> b.addPlaces(14, x, y, data) }
      t.forEach { (x, y, data) -> b.addTile(14, x, y, data) }
      b.finish(mapOf("region" to "test"))
      names = b.names
      addresses = b.addresses
      println("Indexed ${t.size} tiles in ${(System.nanoTime() - started) / 1_000_000} ms: $names names, $addresses house numbers, ${file.length() / 1024} KB")
      search = OfflineSearch { listOf(db) }
    }
  }

  @Test fun decodesTheTileLayers() {
    val (_, _, data) = tiles().first()
    val layers = Mvt.decode(data).map { it.name }
    assertTrue(layers.toString(), "transportation_name" in layers && "housenumber" in layers)
  }

  @Test fun indexHasStreetsAndHouses() {
    assertTrue("names $names", names > 300)
    assertTrue("addresses $addresses", addresses > 1000)
  }

  @Test fun findsTheTown() {
    val r = search.search("Baarn", near = null)
    println("Baarn → ${r.take(3).map { "${it.name} (${it.address})" }}")
    assertEquals("Baarn", r.first().name)
    assertEquals("one Baarn, not one per tile", 1, r.count { it.name == "Baarn" && it.address == null })
  }

  @Test fun findsAStreetWhileTyping() {
    val r = search.search("Wilhelminal", near = baarn)
    println("Wilhelminal → ${r.take(3).map { "${it.name} (${it.address})" }}")
    assertEquals("Wilhelminalaan", r.first().name)
  }

  @Test fun findsAHouseNumberWithItsOwnPosition() {
    val street = search.search("Laanstraat", near = baarn).first()
    val house = search.search("Laanstraat 20 baarn", near = baarn).first()
    println("Laanstraat 20 → ${house.name} (${house.address}) ${house.lat},${house.lon}")
    assertEquals("Laanstraat 20", house.name)
    assertEquals("Baarn", house.address)
    assertTrue(SearchIndexBuilder.approxM(street.lat, street.lon, house.lat, house.lon) < 2000)
  }

  @Test fun accentsAndCaseDoNotMatter() {
    assertEquals(normalizeForSearch("Café 't Hoekje"), "cafe t hoekje")
    val r = search.search("STATION BAARN", near = baarn)
    println("STATION BAARN → ${r.take(3).map { "${it.name} (${it.address})" }}")
    assertTrue(r.isNotEmpty())
  }

  @Test fun reverseGivesTheNearestHouse() {
    val house = search.search("Laanstraat 20", near = baarn).first()
    val back = search.reverse(LatLng(house.lat + 0.00005, house.lon))
    assertNotNull(back)
    println("reverse → ${back!!.name}, ${back.address}")
    assertEquals("Laanstraat 20", back.name)
  }
}

class OfflineRegionsTest {
  @Test fun sizesAreSensible() {
    for (r in OfflineRegions.ALL) {
      println("${r.name}: ${OfflineRegions.estimateBytes(r) / 1_000_000} MB, ${OfflineRegions.searchTiles(r)} z14 tiles")
    }
    val nl = OfflineRegions.byId("nl")!!
    val box = nl.copy(outline = null)
    // The outline leaves out the sea and the neighbours: well under the bounding box.
    assertTrue(OfflineRegions.estimateBytes(nl) < OfflineRegions.estimateBytes(box) * 0.75)
    assertTrue(OfflineRegions.estimateBytes(OfflineRegions.byId("nl-ut")!!) < 150_000_000)
  }
}
