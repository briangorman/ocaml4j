// polylist.ml in Scala: List.map, filter and foldLeft over List[Long].
object polylist {
  def main(a: Array[String]): Unit = Bench.run { () =>
    val l = List.tabulate(1000)(_.toLong)
    var total = 0L
    for (_ <- 1 to 3000) {
      val m = l.map(x => x * 3 + 1)
      val f = m.filter(x => (x & 1) == 0)
      total += f.foldLeft(0L)(_ + _)
    }
    s"$total\n"
  }
}
