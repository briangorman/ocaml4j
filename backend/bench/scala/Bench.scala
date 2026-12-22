// The benchmark driver of bench.ml in Scala: BENCH_ITERS runs of the work, each iteration's time
// on stderr ("iter I MS"), the last result on stdout.
object Bench {
  def run(work: () => String): Unit = {
    val iters = sys.env.getOrElse("BENCH_ITERS", "10").toInt
    var r = ""
    for (i <- 1 to iters) {
      val t0 = System.nanoTime()
      r = work()
      System.err.println(f"iter $i ${(System.nanoTime() - t0) / 1e6}%.3f")
    }
    print(r)
  }
}
