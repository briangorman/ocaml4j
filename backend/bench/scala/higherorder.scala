object higherorder {
  val iterations = 1000000
  def step(x: Int, bias: Int): Int = (x * 33 + bias) & 0xFFFFFF
  def first(x: Int): Int = step(x, 17)
  def second(x: Int): Int = step(x, 29)
  val firstCall: Int => Int = first
  val secondCall: Int => Int = second

  def known(): Int = {
    var state = 1
    var i = 0
    while (i < iterations) {
      state = first(state)
      i += 1
    }
    state
  }

  def dynamic(): Int = {
    var state = 1
    var i = 0
    while (i < iterations) {
      val call = if ((state & 128) == 0) firstCall else secondCall
      state = call(state)
      i += 1
    }
    state
  }

  def escaping(): Int = {
    val calls = Array.tabulate[Int => Int](256) { i =>
      val bias = 2 * i + 17
      x => step(x, bias)
    }
    var state = 1
    var i = 0
    while (i < iterations) {
      val call = calls((state >>> 8) & 255)
      state = call(state)
      i += 1
    }
    state
  }

  def main(args: Array[String]): Unit = {
    val mode = sys.env.getOrElse("BENCH_CALL_MODE", "known")
    val work: () => Int = mode match {
      case "known" => known
      case "dynamic" => dynamic
      case "escaping" => escaping
      case _ => throw new IllegalArgumentException("BENCH_CALL_MODE")
    }
    Bench.run(() => s"$mode ${work()}\n")
  }
}
