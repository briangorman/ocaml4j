// knucleotide.ml in Scala: generate the same input, count substrings, and sort all frequencies.
import scala.collection.mutable

object knucleotide {
  private final class Count(var value: Int)

  private def generate(): String = {
    val sequence = new Array[Char](250000)
    var state = 42
    var i = 0
    while (i < sequence.length) {
      state = (state * 3877 + 29573) % 139968
      val r = state.toDouble / 139968
      sequence(i) = if (r < 0.3) 'a' else if (r < 0.5) 'c' else if (r < 0.7) 'g' else 't'
      i += 1
    }
    new String(sequence)
  }

  private def work(): String = {
    val sequence = generate()
    val result = new StringBuilder
    for (k <- List(1, 2, 3, 4, 6, 12, 18)) {
      val counts = new mutable.HashMap[String, Count](4096, 0.75)
      var i = 0
      while (i <= sequence.length - k) {
        val key = sequence.substring(i, i + k)
        val count = counts.getOrElse(key, null)
        if (count == null) counts(key) = new Count(1)
        else count.value += 1
        i += 1
      }
      val entries = counts.iterator.toArray.sortWith { (a, b) =>
        if (a._2.value != b._2.value) a._2.value > b._2.value
        else a._1.compareTo(b._1) < 0
      }
      for ((key, count) <- entries.take(3)) {
        result.append(key).append(' ').append(count.value).append('\n')
      }
    }
    result.toString
  }

  def main(args: Array[String]): Unit = Bench.run(() => work())
}
