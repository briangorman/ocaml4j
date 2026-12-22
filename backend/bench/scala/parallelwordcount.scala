import java.util.concurrent.FutureTask
import scala.collection.mutable

object parallelwordcount {
  private final class Counter(var value: Int)

  private def addCount(counts: mutable.HashMap[String, Counter], word: String, amount: Int): Unit =
    counts.getOrElseUpdate(word, new Counter(0)).value += amount

  private def countSlice(corpus: Array[String], lo: Int, hi: Int): mutable.HashMap[String, Counter] = {
    val counts = mutable.HashMap.empty[String, Counter]
    var i = lo
    while (i < hi) {
      addCount(counts, corpus(i), 1)
      i += 1
    }
    counts
  }

  def main(args: Array[String]): Unit = {
    val workers = sys.env.getOrElse("BENCH_WORKERS", "1").toInt
    require(workers == 1 || workers == 2 || workers == 4, "BENCH_WORKERS")
    val words = Array.tabulate(512)(i => s"word$i")
    var state = 1
    val corpus = Array.fill(524288) {
      state = (state * 1664525 + 1013904223) & 0xFFFFFF
      val index = state >>> 15
      words(if (index < 256) index & 15 else index - 256 + 16)
    }
    val slice = corpus.length / workers
    Bench.run { () =>
      val tasks = Array.tabulate(workers) { i =>
        val task = new FutureTask[mutable.HashMap[String, Counter]](() => countSlice(corpus, i * slice, (i + 1) * slice))
        new Thread(task).start()
        task
      }
      val totals = mutable.HashMap.empty[String, Counter]
      tasks.foreach(_.get().foreach { (word, count) => addCount(totals, word, count.value) })
      var count = 0
      var checksum = 0
      var i = 0
      while (i < words.length) {
        val n = totals.get(words(i)).fold(0)(_.value)
        count += n
        checksum += (i + 1) * n
        i += 1
      }
      s"${totals.size} $count $checksum\n"
    }
  }
}
