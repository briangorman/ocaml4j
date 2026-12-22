import java.nio.file.{Files, Path}
import scala.jdk.CollectionConverters.*

object jsoncli {
  private val record = """\{"group":([0-9]+),"score":([0-9]+),"active":(true|false)\}""".r

  def main(args: Array[String]): Unit = {
    val lines = Files.readAllLines(Path.of(sys.env("BENCH_JSON_INPUT"))).asScala
    Bench.run(() => {
      val totals = new Array[Int](32)
      for (line <- lines) {
        line match {
          case record(group, score, active) =>
            val amount = score.toInt
            if (active == "true" && amount >= 50) totals(group.toInt) += amount
          case _ => throw new IllegalArgumentException(s"Invalid record: $line")
        }
      }
      totals.mkString(",") + "\n"
    })
  }
}
