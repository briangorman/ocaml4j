// mapfunctor.ml in Scala: the persistent immutable.TreeMap (a red-black tree), as OCaml's Map.
import scala.collection.immutable.TreeMap

object mapfunctor {
  def key(i: Long): Long = (i * 1103515245L + 12345) & 0xFFFFFF
  def main(a: Array[String]): Unit = Bench.run { () =>
    val n = 200000
    var m = TreeMap.empty[Long, Long]
    for (i <- 0 until n) m = m.updated(key(i), i.toLong)
    var s = 0L
    for (i <- 0 until n) m.get(key(i)) match { case Some(v) => s += v; case None => }
    val acc = m.foldLeft(0L) { case (acc, (k, _)) => (acc + k) & 0xFFFFFFF }
    s"${m.size} $s $acc\n"
  }
}
