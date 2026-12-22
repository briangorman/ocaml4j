// hashtbl.ml in Scala: mutable.HashMap.
import scala.collection.mutable

object hashtbl {
  def main(a: Array[String]): Unit = Bench.run { () =>
    val h = mutable.HashMap.empty[Long, Long]
    val n = 200000
    for (i <- 0 until n) h(i * 7919L) = i.toLong
    var s = 0L
    for (r <- 1 to 5; i <- 0 until n) s += h(i * 7919L) * r
    for (i <- 0 to n / 2) h.remove(i * 7919L)
    s"$s ${h.size}\n"
  }
}
