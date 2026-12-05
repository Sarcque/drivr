package app.drivr.ui

import java.time.Instant
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.sin

/**
 * The sun's height above the horizon, degrees, at [lat], [lon] and [at] (NOAA's simple solar
 * position; well within a degree, which is minutes around sunset). Used to switch the map to its
 * night colours: no network, no permission beyond the location the app already has.
 */
fun sunElevationDeg(lat: Double, lon: Double, at: Instant): Double {
  val days = at.epochSecond / 86_400.0 - 10_957.5 // days since J2000.0 (2000-01-01 12:00 UTC)
  val meanLong = Math.toRadians((280.460 + 0.9856474 * days).mod(360.0))
  val meanAnom = Math.toRadians((357.528 + 0.9856003 * days).mod(360.0))
  val eclLong = meanLong + Math.toRadians(1.915) * sin(meanAnom) + Math.toRadians(0.020) * sin(2 * meanAnom)
  val obliq = Math.toRadians(23.439 - 0.0000004 * days)
  val decl = asin(sin(obliq) * sin(eclLong))
  val ra = kotlin.math.atan2(cos(obliq) * sin(eclLong), cos(eclLong))
  // Greenwich mean sidereal time, then the local hour angle.
  val gmst = Math.toRadians((280.46061837 + 360.98564736629 * days).mod(360.0))
  val hourAngle = gmst + Math.toRadians(lon) - ra
  val phi = Math.toRadians(lat)
  return Math.toDegrees(asin(sin(phi) * sin(decl) + cos(phi) * cos(decl) * cos(hourAngle)))
}

/**
 * Night map from just after sunset (sun 3° below the horizon, when headlights are on and a light
 * screen starts to dazzle) until just before sunrise. A little hysteresis so dusk doesn't flip
 * the map back and forth.
 */
fun isNightAt(lat: Double, lon: Double, at: Instant, wasNight: Boolean): Boolean {
  val e = sunElevationDeg(lat, lon, at)
  return if (wasNight) e < -2.0 else e < -3.0
}
