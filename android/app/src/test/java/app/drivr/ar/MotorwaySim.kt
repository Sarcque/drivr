package app.drivr.ar

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan
import kotlin.random.Random

/**
 * A Dutch-style motorway for testing which-lane detection, seen through a phone camera:
 * three 3.5 m lanes running north, solid edge lines (left 0.15 m, right 0.2 m), dashed lane
 * dividers (3 m paint, 9 m gap), a hard shoulder on the right, a crash barrier on the left. From
 * [exitLaneFromY] an exit lane opens on the right, separated by block markings (0.3 m wide,
 * 1 m paint, 3 m gap), and the shoulder ends.
 *
 * x = metres right of the left edge line, y = metres north.
 */
class MotorwayWorld(val exitLaneFromY: Double = 1150.0, val exitLaneToY: Double = 2200.0) {
  val laneW = 3.5
  val lanes = 3

  enum class Light { DAY, NIGHT }

  data class Conditions(
      val light: Light = Light.DAY,
      val rain: Boolean = false,
      /** 1 = fresh paint, 0.3 = badly worn. */
      val paint: Double = 1.0,
      /** Trucks in the neighbouring lanes. */
      val traffic: Boolean = false,
      /** No markings at all (fresh asphalt). */
      val noMarkings: Boolean = false,
  )

  fun lanesAt(y: Double) = if (y in exitLaneFromY..exitLaneToY) lanes + 1 else lanes

  fun laneCentreX(i: Int) = laneW * (i + 0.5)

  /** Paint at (x, y): 0 none, else how bright the paint is relative to fresh. */
  private fun paint(x: Double, y: Double, c: Conditions): Boolean {
    if (c.noMarkings) return false
    // Left edge, solid.
    if (abs(x - 0.0) < 0.075) return true
    // Dividers 1 and 2, dashed 3/9.
    for (k in 1 until lanes) if (abs(x - k * laneW) < 0.075 && ((y % 12.0) + 12.0) % 12.0 < 3.0) return true
    val edge = lanes * laneW
    if (y in exitLaneFromY..exitLaneToY) {
      // Block marking between the right lane and the exit lane, then the exit lane's edge.
      if (abs(x - edge) < 0.15 && ((y % 4.0) + 4.0) % 4.0 < 1.0) return true
      if (abs(x - (edge + laneW)) < 0.1) return true
    } else {
      if (abs(x - edge) < 0.1) return true
    }
    return false
  }

  private fun ground(x: Double, y: Double, c: Conditions): Double {
    val tex = hash(floor(x * 5).toInt(), floor(y * 5).toInt()) * 10.0 - 5.0
    val edge = lanes * laneW
    val asphaltTo = if (y in exitLaneFromY..exitLaneToY) edge + laneW + 0.5 else edge + 3.0
    return when {
      x < -1.2 -> 95.0 + tex * 1.5 // verge behind the barrier
      x < asphaltTo -> {
        if (paint(x, y, c)) 80.0 + 125.0 * c.paint + tex * 0.5
        else if (x > edge + 0.1 && y !in exitLaneFromY..exitLaneToY) 88.0 + tex // shoulder, a bit lighter
        else 78.0 + tex
      }
      else -> 92.0 + tex * 1.5 // grass
    }
  }

  /** A truck: its back is a box [x0, x1] wide, up to 3.6 m high, at [y]. */
  data class Truck(val x0: Double, val x1: Double, val y: Double)

  /** Trucks in the lanes beside lane [carLane], at fixed distances ahead that slowly change. */
  fun trucks(t: Double, carY: Double, carLane: Int, c: Conditions): List<Truck> {
    if (!c.traffic) return emptyList()
    val out = ArrayList<Truck>()
    for (side in listOf(-1, 1)) {
      val lane = carLane + side
      if (lane !in 0 until lanes) continue
      val ahead = 14.0 + 10.0 * (1 + sin(t * 0.3 + side))
      val cx = laneCentreX(lane)
      out += Truck(cx - 1.25, cx + 1.25, carY + ahead)
    }
    return out
  }

  /** Renders the camera's view, [w] x [h] upright. [cam] = camera (x, y), height in the pose. */
  /** Material of the last sample, for colour pictures: 0 asphalt, 1 paint, 2 grass, 3 sky, 4 barrier, 5 truck, 6 dashboard. */
  private var mat = 0

  fun render(camX: Double, camY: Double, pose: CameraPose, w: Int, h: Int, fovDeg: Double, c: Conditions, trucks: List<Truck>, seed: Int, rgbOut: IntArray? = null): LumaImage {
    val f = (max(w, h) / 2.0) / tan(Math.toRadians(fovDeg) / 2.0)
    val (fwd, rgt, up) = basis(pose)
    val px = FloatArray(w * h)
    val rnd = Random(seed)
    fun sample(uu: Double, vv: Double): Double {
      val a = (uu - w / 2.0) / f
      val b = (h / 2.0 - vv) / f
      val dx = fwd.x + a * rgt.x + b * up.x
      val dy = fwd.y + a * rgt.y + b * up.y
      val dz = fwd.z + a * rgt.z + b * up.z
      val n = sqrt(dx * dx + dy * dy + dz * dz)
      // Dashboard.
      if (dz / n < -sin(Math.toRadians(13.0))) { mat = 6; return 24.0 }
      var lum: Double
      var dist: Double
      if (dz >= -1e-4) {
        lum = if (c.light == Light.NIGHT) 12.0 else 205.0 - 40.0 * (vv / h)
        dist = 1e4
        mat = 3
      } else {
        val t = pose.heightM / -dz
        val gx = camX + dx * t
        val gy = camY + dy * t
        lum = ground(gx, gy, c)
        mat = if (lum > 150) 1 else if (gx < -1.2 || gx > lanes * laneW + 3.0 && gy !in exitLaneFromY..exitLaneToY || gx > lanes * laneW + laneW + 0.5) 2 else 0
        dist = t * sqrt(dx * dx + dy * dy)
        // Barrier on the left: a grey band 0.75 m high at x = -0.9.
        if (dx < 0) {
          val tb = (-0.9 - camX) / dx
          if (tb > 0 && tb < t) {
            val z = pose.heightM + dz * tb
            if (z in 0.0..0.75) {
              lum = 150.0 + 20.0 * hash((camY + dy * tb).toInt(), 1)
              mat = 4
              dist = tb * sqrt(dx * dx + dy * dy)
            }
          }
        }
        if (c.light == Light.DAY) lum += (175.0 - lum) * (1.0 - exp(-dist / 400.0))
      }
      // Trucks: the back panel at its y.
      for (tr in trucks) {
        if (dy <= 0) continue
        val tt = (tr.y - camY) / dy
        if (tt <= 0) continue
        val x = camX + dx * tt
        val z = pose.heightM + dz * tt
        val groundT = if (dz < 0) pose.heightM / -dz else Double.MAX_VALUE
        if (tt < groundT && x in tr.x0..tr.x1 && z in 0.4..3.6) {
          lum = if (z < 1.2 && (x < tr.x0 + 0.3 || x > tr.x1 - 0.3)) 170.0 else 60.0 + 8.0 * hash((x * 3).toInt(), (z * 3).toInt())
          mat = 5
          dist = tt
        }
      }
      if (c.light == Light.NIGHT) {
        // Dipped headlights: the road is lit to about 40-60 m, falling off fast; paint is
        // retroreflective and stays brighter than asphalt.
        val lit = 1.0 / (1.0 + (dist / 28.0) * (dist / 28.0))
        lum = 6.0 + (lum - 40.0).coerceAtLeast(0.0) * 1.1 * lit
      }
      return lum
    }
    val mats = ByteArray(w * h)
    for (v in 0 until h) for (u in 0 until w) {
      px[v * w + u] = sample(u + 0.5, v + 0.5).toFloat()
      mats[v * w + u] = mat.toByte()
    }
    // The lens and the sensor's own processing: a little soft.
    run {
      val t = px.copyOf()
      for (v in 1 until h - 1) for (u in 1 until w - 1) {
        val i = v * w + u
        px[i] = (t[i] * 4 + t[i - 1] + t[i + 1] + t[i - w] + t[i + w]) / 8f
      }
    }
    if (c.rain) {
      val src = px.copyOf()
      val k = w / 192.0
      repeat(150) {
        val cx = rnd.nextInt(w)
        val cy = rnd.nextInt(h)
        val rad = (rnd.nextInt(2, 7) * k).toInt()
        for (v in max(0, cy - rad) until min(h, cy + rad)) for (u in max(0, cx - rad) until min(w, cx + rad)) {
          val d = hypot((u - cx).toDouble(), (v - cy).toDouble())
          if (d > rad) continue
          val su = (cx - (u - cx) * 2).coerceIn(0, w - 1)
          val sv = (cy - (v - cy) * 2).coerceIn(0, h - 1)
          px[v * w + u] = src[sv * w + su] * 0.8f + (if (d > rad - 1.2) 35f else 10f) + 15f
        }
      }
      // Water film: soft, and the wet road reflects the sky (less contrast).
      val t = px.copyOf()
      for (v in 1 until h - 1) for (u in 1 until w - 1) {
        val i = v * w + u
        px[i] = (t[i] * 4 + t[i - 1] + t[i + 1] + t[i - w] + t[i + w]) / 8f
      }
      for (i in px.indices) px[i] = px[i] * 0.8f + 30f
    }
    val noise = if (c.light == Light.NIGHT) 6f else 3f
    for (i in px.indices) px[i] = (px[i] + gauss(rnd) * noise).coerceIn(0f, 255f)
    if (rgbOut != null) {
      val tints = arrayOf(
          floatArrayOf(0.97f, 0.99f, 1.05f), floatArrayOf(1f, 1f, 1f), floatArrayOf(0.72f, 1.12f, 0.55f),
          floatArrayOf(0.78f, 0.9f, 1.15f), floatArrayOf(1f, 1f, 1f), floatArrayOf(1.1f, 0.95f, 0.85f), floatArrayOf(1f, 1f, 1f))
      for (i in px.indices) {
        val t = tints[mats[i].toInt()]
        val l = px[i]
        fun ch(k: Float) = (l * k).coerceIn(0f, 255f).toInt()
        rgbOut[i] = (0xFF shl 24) or (ch(t[0]) shl 16) or (ch(t[1]) shl 8) or ch(t[2])
      }
    }
    return LumaImage(w, h, px)
  }

  private fun hash(a: Int, b: Int): Double {
    var hh = a * 374761393 + b * 668265263
    hh = (hh xor (hh ushr 13)) * 1274126177
    return ((hh xor (hh ushr 16)) and 0xFFFF) / 65535.0
  }

  private fun gauss(r: Random): Float {
    val u1 = r.nextDouble().coerceAtLeast(1e-9)
    val u2 = r.nextDouble()
    return (sqrt(-2.0 * kotlin.math.ln(u1)) * cos(2 * PI * u2)).toFloat()
  }
}

/**
 * The drive: 100 km/h, starting in the left lane, three lane changes to the right (4 s each),
 * the last one into the exit lane once it has opened.
 */
class MotorwayDrive(private val world: MotorwayWorld, val speed: Double = 27.8) {
  /** (time, lane from) for each lane change; each takes [changeS]. */
  val changes = listOf(12.0 to 0, 28.0 to 1, 44.0 to 2)
  val changeS = 4.0
  val durationS = 58.0

  data class State(val t: Double, val x: Double, val y: Double, val headingDeg: Double, val lane: Int)

  fun at(t: Double): State {
    var x = world.laneCentreX(0)
    var lane = 0
    var vx = 0.0
    for ((t0, from) in changes) {
      if (t < t0) break
      val u = ((t - t0) / changeS).coerceIn(0.0, 1.0)
      val k = u * u * (3 - 2 * u)
      x = world.laneCentreX(from) + world.laneW * k
      vx = if (u < 1.0) world.laneW * 6 * u * (1 - u) / changeS else 0.0
      // The lane the car is in: the one its centre is in.
      lane = if (k < 0.5) from else from + 1
    }
    val y = 200.0 + speed * t
    return State(t, x, y, Math.toDegrees(atan2(vx, speed)), lane)
  }
}

/** Box-averages [img] down to [longSide] on its long side, like the app's 256 px analysis image. */
fun downsample(img: LumaImage, longSide: Int): LumaImage {
  val scale = max(img.width, img.height).toDouble() / longSide
  val w = (img.width / scale).toInt()
  val h = (img.height / scale).toInt()
  val out = FloatArray(w * h)
  for (y in 0 until h) for (x in 0 until w) {
    val x0 = (x * scale).toInt()
    val y0 = (y * scale).toInt()
    val x1 = min(img.width, ((x + 1) * scale).toInt().coerceAtLeast(x0 + 1))
    val y1 = min(img.height, ((y + 1) * scale).toInt().coerceAtLeast(y0 + 1))
    var s = 0f
    var n = 0
    for (yy in y0 until y1) for (xx in x0 until x1) { s += img[xx, yy]; n++ }
    out[y * w + x] = s / n
  }
  return LumaImage(w, h, out)
}
