// spectralnorm.ml in Scala.
object spectralnorm {
  def evalA(i: Int, j: Int): Double = 1.0 / ((i + j) * (i + j + 1) / 2 + i + 1)

  def aTimesU(u: Array[Double], v: Array[Double]): Unit =
    for (i <- v.indices) {
      var s = 0.0
      var j = 0
      while (j < v.length) { s += evalA(i, j) * u(j); j += 1 }
      v(i) = s
    }

  def atTimesU(u: Array[Double], v: Array[Double]): Unit =
    for (i <- v.indices) {
      var s = 0.0
      var j = 0
      while (j < v.length) { s += evalA(j, i) * u(j); j += 1 }
      v(i) = s
    }

  def ataTimesU(u: Array[Double], v: Array[Double]): Unit = {
    val w = new Array[Double](u.length)
    aTimesU(u, w); atTimesU(w, v)
  }

  def main(a: Array[String]): Unit = Bench.run { () =>
    val n = 400
    val u = Array.fill(n)(1.0); val v = new Array[Double](n)
    for (_ <- 0 to 9) { ataTimesU(u, v); ataTimesU(v, u) }
    var vv = 0.0; var vbv = 0.0
    for (i <- 0 until n) { vv += v(i) * v(i); vbv += u(i) * v(i) }
    f"${math.sqrt(vbv / vv)}%.9f\n"
  }
}
