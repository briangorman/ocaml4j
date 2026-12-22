// fannkuch.ml in Scala: the imperative algorithm over Int arrays.
object fannkuch {
  def fannkuch(n: Int): (Int, Int) = {
    val perm = new Array[Int](n); val perm1 = Array.tabulate(n)(i => i); val count = new Array[Int](n)
    var maxflips = 0; var checksum = 0; var permcount = 0; var r = n
    while (true) {
      while (r != 1) { count(r - 1) = r; r -= 1 }
      System.arraycopy(perm1, 0, perm, 0, n)
      var flips = 0
      var k = perm(0)
      while (k != 0) {
        var i = 0; var j = k
        while (i < j) { val t = perm(i); perm(i) = perm(j); perm(j) = t; i += 1; j -= 1 }
        flips += 1; k = perm(0)
      }
      if (flips > maxflips) maxflips = flips
      checksum += (if ((permcount & 1) == 0) flips else -flips)
      var more = true
      while (more) {
        if (r == n) return (checksum, maxflips)
        val perm0 = perm1(0)
        var i = 0
        while (i < r) { perm1(i) = perm1(i + 1); i += 1 }
        perm1(r) = perm0
        count(r) -= 1
        if (count(r) > 0) more = false else r += 1
      }
      permcount += 1
    }
    (checksum, maxflips)
  }

  def main(a: Array[String]): Unit = Bench.run { () =>
    val (c, m) = fannkuch(10)
    s"$c\nPfannkuchen(10) = $m\n"
  }
}
