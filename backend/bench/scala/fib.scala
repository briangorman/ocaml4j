// fib.ml in Scala.
object fib {
  def fib(n: Long): Long = if (n < 2) 1 else fib(n - 1) + fib(n - 2)
  def main(a: Array[String]): Unit = Bench.run(() => s"${fib(30)}\n")
}
