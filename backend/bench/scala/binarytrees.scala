// binarytrees.ml in Scala: a sealed trait of case classes.
sealed trait Tree
case object Leaf extends Tree
final case class Node(l: Tree, r: Tree) extends Tree

object binarytrees {
  def make(d: Int): Tree = if (d == 0) Node(Leaf, Leaf) else Node(make(d - 1), make(d - 1))
  def check(t: Tree): Long = t match {
    case Leaf => 0
    case Node(l, r) => 1 + check(l) + check(r)
  }
  def main(a: Array[String]): Unit = Bench.run { () =>
    val maxDepth = 16
    val b = new StringBuilder
    val longLived = make(maxDepth)
    for (d <- 4 to maxDepth by 2) {
      val iters = 1 << (maxDepth - d + 4)
      var c = 0L
      for (_ <- 1 to iters) c += check(make(d))
      b ++= s"$iters trees of depth $d check $c\n"
    }
    b ++= s"long lived tree of depth $maxDepth check ${check(longLived)}\n"
    b.toString
  }
}
