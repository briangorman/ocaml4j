// Port of Are We Fast Yet's harness (benchmarks/Java/src/Harness.java, Run.java and
// Benchmark.java; MIT License, see ../LICENSE), with the same arguments and output:
//   Harness BENCHMARK [NUM-ITERATIONS [INNER-ITERATIONS]]
package awfy

abstract class Benchmark {
  def benchmark(): Any
  def verifyResult(result: Any): Boolean

  def innerBenchmarkLoop(innerIterations: Int): Boolean = {
    var i = 0
    while (i < innerIterations) {
      if (!verifyResult(benchmark())) {
        return false
      }
      i += 1
    }
    true
  }
}

final class Run(name: String) {
  private val benchmarkSuite: () => Benchmark = Run.getSuiteFromName(name)
  private var numIterations = 1
  private var innerIterations = 1
  private var total = 0L

  def runBenchmark(): Unit = {
    println(s"Starting $name benchmark ...")
    doRuns(benchmarkSuite())
    reportBenchmark()
    println()
  }

  private def measure(bench: Benchmark): Unit = {
    val startTime = System.nanoTime()
    if (!bench.innerBenchmarkLoop(innerIterations)) {
      throw new RuntimeException("Benchmark failed with incorrect result")
    }
    val endTime = System.nanoTime()
    val runTime = (endTime - startTime) / 1000
    printResult(runTime)
    total += runTime
  }

  private def doRuns(bench: Benchmark): Unit = {
    var i = 0
    while (i < numIterations) {
      measure(bench)
      i += 1
    }
  }

  private def reportBenchmark(): Unit =
    println(s"$name: iterations=$numIterations average: ${total / numIterations}us total: ${total}us\n")

  private def printResult(runTime: Long): Unit = println(s"$name: iterations=1 runtime: ${runTime}us")

  def printTotal(): Unit = println(s"Total Runtime: ${total}us")

  def setNumIterations(n: Int): Unit = numIterations = n
  def setInnerIterations(n: Int): Unit = innerIterations = n
}

object Run {
  private def getSuiteFromName(name: String): () => Benchmark = name match {
    case "Bounce"     => () => new Bounce()
    case "CD"         => () => new CD()
    case "DeltaBlue"  => () => new DeltaBlue()
    case "Havlak"     => () => new Havlak()
    case "Json"       => () => new Json()
    case "List"       => () => new awfy.List()
    case "Mandelbrot" => () => new Mandelbrot()
    case "NBody"      => () => new NBody()
    case "Permute"    => () => new Permute()
    case "Queens"     => () => new Queens()
    case "Richards"   => () => new Richards()
    case "Sieve"      => () => new Sieve()
    case "Storage"    => () => new Storage()
    case "Towers"     => () => new Towers()
    case _            => throw new RuntimeException("No benchmark found with the name: " + name)
  }
}

object Harness {
  def main(args: Array[String]): Unit = {
    if (args.length < 1) {
      println("Harness benchmark [num-iterations [inner-iter]]")
      System.exit(1)
    }
    val run = new Run(args(0))
    if (args.length > 1) {
      run.setNumIterations(args(1).toInt)
      if (args.length > 2) {
        run.setInnerIterations(args(2).toInt)
      }
    }
    run.runBenchmark()
    run.printTotal()
  }
}
