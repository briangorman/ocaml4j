// Port of Are We Fast Yet's NBody (benchmarks/Java/src/NBody.java and nbody/; from the
// Computer Language Benchmarks Game, revised BSD license, see ../LICENSE).
package awfy

object Body {
  final val PI = 3.141592653589793
  final val SOLAR_MASS = 4 * PI * PI
  final val DAYS_PER_YER = 365.24

  def jupiter() = new Body(4.84143144246472090e+00, -1.16032004402742839e+00, -1.03622044471123109e-01,
    1.66007664274403694e-03, 7.69901118419740425e-03, -6.90460016972063023e-05, 9.54791938424326609e-04)
  def saturn() = new Body(8.34336671824457987e+00, 4.12479856412430479e+00, -4.03523417114321381e-01,
    -2.76742510726862411e-03, 4.99852801234917238e-03, 2.30417297573763929e-05, 2.85885980666130812e-04)
  def uranus() = new Body(1.28943695621391310e+01, -1.51111514016986312e+01, -2.23307578892655734e-01,
    2.96460137564761618e-03, 2.37847173959480950e-03, -2.96589568540237556e-05, 4.36624404335156298e-05)
  def neptune() = new Body(1.53796971148509165e+01, -2.59193146099879641e+01, 1.79258772950371181e-01,
    2.68067772490389322e-03, 1.62824170038242295e-03, -9.51592254519715870e-05, 5.15138902046611451e-05)
  def sun() = new Body(0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 1.0)
}

final class Body(var x: Double, var y: Double, var z: Double, vx0: Double, vy0: Double, vz0: Double, mass0: Double) {
  import Body.*

  var vx: Double = vx0 * DAYS_PER_YER
  var vy: Double = vy0 * DAYS_PER_YER
  var vz: Double = vz0 * DAYS_PER_YER
  val mass: Double = mass0 * SOLAR_MASS

  def offsetMomentum(px: Double, py: Double, pz: Double): Unit = {
    vx = 0.0 - (px / SOLAR_MASS)
    vy = 0.0 - (py / SOLAR_MASS)
    vz = 0.0 - (pz / SOLAR_MASS)
  }
}

final class NBodySystem {
  private val bodies: Array[Body] = createBodies()

  def createBodies(): Array[Body] = {
    val bodies = Array(Body.sun(), Body.jupiter(), Body.saturn(), Body.uranus(), Body.neptune())
    var px = 0.0
    var py = 0.0
    var pz = 0.0
    for (b <- bodies) {
      px += b.vx * b.mass
      py += b.vy * b.mass
      pz += b.vz * b.mass
    }
    bodies(0).offsetMomentum(px, py, pz)
    bodies
  }

  def advance(dt: Double): Unit = {
    var i = 0
    while (i < bodies.length) {
      val iBody = bodies(i)
      var j = i + 1
      while (j < bodies.length) {
        val jBody = bodies(j)
        val dx = iBody.x - jBody.x
        val dy = iBody.y - jBody.y
        val dz = iBody.z - jBody.z
        val dSquared = dx * dx + dy * dy + dz * dz
        val distance = Math.sqrt(dSquared)
        val mag = dt / (dSquared * distance)
        iBody.vx = iBody.vx - (dx * jBody.mass * mag)
        iBody.vy = iBody.vy - (dy * jBody.mass * mag)
        iBody.vz = iBody.vz - (dz * jBody.mass * mag)
        jBody.vx = jBody.vx + (dx * iBody.mass * mag)
        jBody.vy = jBody.vy + (dy * iBody.mass * mag)
        jBody.vz = jBody.vz + (dz * iBody.mass * mag)
        j += 1
      }
      i += 1
    }
    for (body <- bodies) {
      body.x = body.x + dt * body.vx
      body.y = body.y + dt * body.vy
      body.z = body.z + dt * body.vz
    }
  }

  def energy(): Double = {
    var e = 0.0
    var i = 0
    while (i < bodies.length) {
      val iBody = bodies(i)
      e += 0.5 * iBody.mass * (iBody.vx * iBody.vx + iBody.vy * iBody.vy + iBody.vz * iBody.vz)
      var j = i + 1
      while (j < bodies.length) {
        val jBody = bodies(j)
        val dx = iBody.x - jBody.x
        val dy = iBody.y - jBody.y
        val dz = iBody.z - jBody.z
        val distance = Math.sqrt(dx * dx + dy * dy + dz * dz)
        e -= (iBody.mass * jBody.mass) / distance
        j += 1
      }
      i += 1
    }
    e
  }
}

final class NBody extends Benchmark {
  override def innerBenchmarkLoop(innerIterations: Int): Boolean = {
    val system = new NBodySystem()
    var i = 0
    while (i < innerIterations) {
      system.advance(0.01)
      i += 1
    }
    verifyResult(system.energy(), innerIterations)
  }

  private def verifyResult(result: Double, innerIterations: Int): Boolean = {
    if (innerIterations == 250000) {
      return result == -0.1690859889909308
    }
    if (innerIterations == 1) {
      return result == -0.16907495402506745
    }
    println(s"No verification result for $innerIterations found")
    println(s"Result is: $result")
    false
  }

  override def benchmark(): Any = throw new RuntimeException("Should never be reached")
  override def verifyResult(result: Any): Boolean = throw new RuntimeException("Should never be reached")
}
