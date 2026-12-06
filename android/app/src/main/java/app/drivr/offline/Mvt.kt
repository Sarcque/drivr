package app.drivr.offline

/**
 * A minimal Mapbox Vector Tile (MVT 2.1) reader: just enough to pull names, points and lines out of
 * the OpenMapTiles tiles the map already downloaded, for the offline search index. No protobuf
 * library; the format is small (https://github.com/mapbox/vector-tile-spec).
 */
object Mvt {
  class Feature(
      val type: Int,
      val props: Map<String, Any>,
      /** Parts (points, or the vertices of each line / ring) in tile units, x then y. */
      val parts: List<IntArray>,
  ) {
    fun str(key: String): String? = props[key] as? String
  }

  class Layer(val name: String, val extent: Int, val features: List<Feature>)

  const val POINT = 1
  const val LINESTRING = 2
  const val POLYGON = 3

  /** Layers of [tile] whose name is in [wanted] (all when null); others are skipped undecoded. */
  fun decode(tile: ByteArray, wanted: Set<String>? = null): List<Layer> {
    val out = ArrayList<Layer>()
    val r = Pb(tile, 0, tile.size)
    while (r.more()) {
      val key = r.varint().toInt()
      if (key == (3 shl 3 or 2)) {
        val len = r.varint().toInt()
        decodeLayer(tile, r.pos, r.pos + len, wanted)?.let(out::add)
        r.pos += len
      } else r.skip(key and 7)
    }
    return out
  }

  private fun decodeLayer(buf: ByteArray, start: Int, end: Int, wanted: Set<String>?): Layer? {
    var name = ""
    var extent = 4096
    val keys = ArrayList<String>()
    val values = ArrayList<Any>()
    val featureRanges = ArrayList<Long>()
    val r = Pb(buf, start, end)
    while (r.more()) {
      val key = r.varint().toInt()
      when (key ushr 3) {
        1 -> name = r.string()
        2 -> { val len = r.varint().toInt(); featureRanges += (r.pos.toLong() shl 32) or len.toLong(); r.pos += len }
        3 -> keys += r.string()
        4 -> { val len = r.varint().toInt(); values += value(buf, r.pos, r.pos + len); r.pos += len }
        5 -> extent = r.varint().toInt()
        else -> r.skip(key and 7)
      }
    }
    if (wanted != null && name !in wanted) return null
    val features = featureRanges.map {
      val s = (it ushr 32).toInt()
      feature(buf, s, s + (it and 0xffffffffL).toInt(), keys, values)
    }
    return Layer(name, extent, features)
  }

  private fun value(buf: ByteArray, start: Int, end: Int): Any {
    val r = Pb(buf, start, end)
    var v: Any = ""
    while (r.more()) {
      val key = r.varint().toInt()
      v = when (key ushr 3) {
        1 -> r.string()
        2 -> java.lang.Float.intBitsToFloat(r.fixed32())
        3 -> java.lang.Double.longBitsToDouble(r.fixed64())
        4, 5 -> r.varint()
        6 -> r.varint().let { (it ushr 1) xor -(it and 1) }
        7 -> r.varint() != 0L
        else -> { r.skip(key and 7); v }
      }
    }
    return v
  }

  private fun feature(buf: ByteArray, start: Int, end: Int, keys: List<String>, values: List<Any>): Feature {
    var type = 0
    val props = HashMap<String, Any>()
    var geom = IntArray(0)
    val r = Pb(buf, start, end)
    while (r.more()) {
      val key = r.varint().toInt()
      when (key ushr 3) {
        2 -> {
          val len = r.varint().toInt()
          val e = r.pos + len
          while (r.pos < e) {
            val k = r.varint().toInt()
            val v = r.varint().toInt()
            if (k < keys.size && v < values.size) props[keys[k]] = values[v]
          }
        }
        3 -> type = r.varint().toInt()
        4 -> {
          val len = r.varint().toInt()
          val e = r.pos + len
          val list = IntArrayBuilder()
          while (r.pos < e) list.add(r.varint().toInt())
          geom = list.toArray()
        }
        else -> r.skip(key and 7)
      }
    }
    return Feature(type, props, geometry(geom, type == POINT))
  }

  /**
   * Command stream → parts. A (multi)point gives one part per point: OpenMapTiles merges every house
   * with the same number in a tile into one MultiPoint. ClosePath doesn't repeat the first vertex.
   */
  private fun geometry(cmds: IntArray, points: Boolean): List<IntArray> {
    val parts = ArrayList<IntArray>()
    var cur: IntArrayBuilder? = null
    var x = 0
    var y = 0
    var i = 0
    while (i < cmds.size) {
      val c = cmds[i++]
      val id = c and 7
      val count = c ushr 3
      when (id) {
        1, 2 -> repeat(count) {
          if (i + 1 >= cmds.size) return parts.also { p -> cur?.let { p += it.toArray() } }
          x += zz(cmds[i++]); y += zz(cmds[i++])
          if (id == 1 || points) { cur?.let { parts += it.toArray() }; cur = IntArrayBuilder() }
          cur!!.add(x); cur!!.add(y)
        }
        7 -> {}
        else -> return parts
      }
    }
    cur?.let { parts += it.toArray() }
    return parts
  }

  private fun zz(n: Int) = (n ushr 1) xor -(n and 1)

  private class IntArrayBuilder {
    var a = IntArray(16)
    var n = 0
    fun add(v: Int) { if (n == a.size) a = a.copyOf(n * 2); a[n++] = v }
    fun toArray() = a.copyOf(n)
  }

  /** Protobuf wire reader over a slice. */
  private class Pb(val b: ByteArray, var pos: Int, val end: Int) {
    fun more() = pos < end
    fun varint(): Long {
      var result = 0L
      var shift = 0
      while (true) {
        val byte = b[pos++].toInt()
        result = result or ((byte and 0x7f).toLong() shl shift)
        if (byte and 0x80 == 0) return result
        shift += 7
      }
    }
    fun string(): String { val len = varint().toInt(); return String(b, pos, len, Charsets.UTF_8).also { pos += len } }
    fun fixed32(): Int { var v = 0; for (k in 0 until 4) v = v or ((b[pos + k].toInt() and 0xff) shl (8 * k)); pos += 4; return v }
    fun fixed64(): Long { var v = 0L; for (k in 0 until 8) v = v or ((b[pos + k].toLong() and 0xff) shl (8 * k)); pos += 8; return v }
    fun skip(wire: Int) {
      when (wire) {
        0 -> varint()
        1 -> pos += 8
        2 -> pos += varint().toInt()
        5 -> pos += 4
        else -> error("Unsupported wire type $wire")
      }
    }
  }
}
