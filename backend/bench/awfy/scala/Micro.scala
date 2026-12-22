// Ports of Are We Fast Yet's micro benchmarks (benchmarks/Java/src): Bounce, List, Permute,
// Queens, Sieve, Storage and Towers (based on the SOM class library, MIT License) and
// Mandelbrot (Copyright (C) 2004-2013 Brent Fulgham, revised BSD license); see ../LICENSE.
package awfy

import awfy.som.Random

object Bounce {
  private final class Ball(random: Random) {
    private var x = random.next() % 500
    private var y = random.next() % 500
    private var xVel = (random.next() % 300) - 150
    private var yVel = (random.next() % 300) - 150

    def bounce(): Boolean = {
      val xLimit = 500
      val yLimit = 500
      var bounced = false
      x += xVel
      y += yVel
      if (x > xLimit) { x = xLimit; xVel = 0 - Math.abs(xVel); bounced = true }
      if (x < 0) { x = 0; xVel = Math.abs(xVel); bounced = true }
      if (y > yLimit) { y = yLimit; yVel = 0 - Math.abs(yVel); bounced = true }
      if (y < 0) { y = 0; yVel = Math.abs(yVel); bounced = true }
      bounced
    }
  }
}

final class Bounce extends Benchmark {
  import Bounce.Ball

  override def benchmark(): Any = {
    val random = new Random()
    val ballCount = 100
    var bounces = 0
    val balls = Array.fill(ballCount)(new Ball(random))
    var i = 0
    while (i < 50) {
      for (ball <- balls) {
        if (ball.bounce()) {
          bounces += 1
        }
      }
      i += 1
    }
    bounces
  }

  override def verifyResult(result: Any): Boolean = 1331 == result.asInstanceOf[Int]
}

object List {
  private final class Element(private val v: Any) {
    private var next: Element = null

    def length(): Int = if (next == null) 1 else 1 + next.length()
    def getVal: Any = v
    def getNext: Element = next
    def setNext(e: Element): Unit = next = e
  }
}

final class List extends Benchmark {
  import List.Element

  override def benchmark(): Any = {
    val result = tail(makeList(15), makeList(10), makeList(6))
    result.length()
  }

  private def makeList(length: Int): Element =
    if (length == 0) null
    else {
      val e = new Element(length)
      e.setNext(makeList(length - 1))
      e
    }

  private def isShorterThan(x: Element, y: Element): Boolean = {
    var xTail = x
    var yTail = y
    while (yTail != null) {
      if (xTail == null) {
        return true
      }
      xTail = xTail.getNext
      yTail = yTail.getNext
    }
    false
  }

  private def tail(x: Element, y: Element, z: Element): Element =
    if (isShorterThan(y, x)) tail(tail(x.getNext, y, z), tail(y.getNext, z, x), tail(z.getNext, x, y))
    else z

  override def verifyResult(result: Any): Boolean = 10 == result.asInstanceOf[Int]
}

final class Mandelbrot extends Benchmark {
  override def innerBenchmarkLoop(innerIterations: Int): Boolean =
    verifyResult(mandelbrot(innerIterations), innerIterations)

  override def benchmark(): Any = throw new RuntimeException("Should never be reached")
  override def verifyResult(result: Any): Boolean = throw new RuntimeException("Should never be reached")

  private def verifyResult(result: Int, innerIterations: Int): Boolean = innerIterations match {
    case 1    => result == 128
    case 30   => result == 13243
    case 50   => result == 37233
    case 80   => result == 84972
    case 130  => result == 232154
    case 220  => result == 639352
    case 370  => result == 1785368
    case 500  => result == 3233055
    case 600  => result == 4605659
    case 750  => result == 7201862
    case 1000 => result == 12761391
    case 1700 => result == 36933170
    case 2800 => result == 99817673
    case _ =>
      println(s"No verification result for $innerIterations found")
      println(s"Result is: $result")
      false
  }

  private def mandelbrot(size: Int): Int = {
    var sum = 0
    var byteAcc = 0
    var bitNum = 0
    var y = 0
    while (y < size) {
      val ci = (2.0 * y / size) - 1.0
      var x = 0
      while (x < size) {
        var zrzr = 0.0
        var zi = 0.0
        var zizi = 0.0
        val cr = (2.0 * x / size) - 1.5
        var z = 0
        var notDone = true
        var escape = 0
        while (notDone && z < 50) {
          val zr = zrzr - zizi + cr
          zi = 2.0 * zr * zi + ci
          zrzr = zr * zr
          zizi = zi * zi
          if (zrzr + zizi > 4.0) {
            notDone = false
            escape = 1
          }
          z += 1
        }
        byteAcc = (byteAcc << 1) + escape
        bitNum += 1
        if (bitNum == 8) {
          sum += byteAcc
          byteAcc = 0
          bitNum = 0
        } else if (x == size - 1) {
          byteAcc <<= (8 - bitNum)
          sum += byteAcc
          byteAcc = 0
          bitNum = 0
        }
        x += 1
      }
      y += 1
    }
    sum
  }
}

final class Permute extends Benchmark {
  private var count = 0
  private var v: Array[Int] = null

  override def benchmark(): Any = {
    count = 0
    v = new Array[Int](6)
    permute(6)
    count
  }

  private def permute(n: Int): Unit = {
    count += 1
    if (n != 0) {
      val n1 = n - 1
      permute(n1)
      var i = n1
      while (i >= 0) {
        swap(n1, i)
        permute(n1)
        swap(n1, i)
        i -= 1
      }
    }
  }

  private def swap(i: Int, j: Int): Unit = {
    val tmp = v(i)
    v(i) = v(j)
    v(j) = tmp
  }

  override def verifyResult(result: Any): Boolean = result.asInstanceOf[Int] == 8660
}

final class Queens extends Benchmark {
  private var freeMaxs: Array[Boolean] = null
  private var freeRows: Array[Boolean] = null
  private var freeMins: Array[Boolean] = null
  private var queenRows: Array[Int] = null

  override def benchmark(): Any = {
    var result = true
    var i = 0
    while (i < 10) {
      result = result && queens()
      i += 1
    }
    result
  }

  private def queens(): Boolean = {
    freeRows = Array.fill(8)(true)
    freeMaxs = Array.fill(16)(true)
    freeMins = Array.fill(16)(true)
    queenRows = Array.fill(8)(-1)
    placeQueen(0)
  }

  private def placeQueen(c: Int): Boolean = {
    var r = 0
    while (r < 8) {
      if (getRowColumn(r, c)) {
        queenRows(r) = c
        setRowColumn(r, c, false)
        if (c == 7) {
          return true
        }
        if (placeQueen(c + 1)) {
          return true
        }
        setRowColumn(r, c, true)
      }
      r += 1
    }
    false
  }

  private def getRowColumn(r: Int, c: Int): Boolean = freeRows(r) && freeMaxs(c + r) && freeMins(c - r + 7)

  private def setRowColumn(r: Int, c: Int, v: Boolean): Unit = {
    freeRows(r) = v
    freeMaxs(c + r) = v
    freeMins(c - r + 7) = v
  }

  override def verifyResult(result: Any): Boolean = result.asInstanceOf[Boolean]
}

final class Sieve extends Benchmark {
  override def benchmark(): Any = {
    val flags = Array.fill(5000)(true)
    sieve(flags, 5000)
  }

  private def sieve(flags: Array[Boolean], size: Int): Int = {
    var primeCount = 0
    var i = 2
    while (i <= size) {
      if (flags(i - 1)) {
        primeCount += 1
        var k = i + i
        while (k <= size) {
          flags(k - 1) = false
          k += i
        }
      }
      i += 1
    }
    primeCount
  }

  override def verifyResult(result: Any): Boolean = 669 == result.asInstanceOf[Int]
}

final class Storage extends Benchmark {
  private var count = 0

  override def benchmark(): Any = {
    val random = new Random()
    count = 0
    buildTreeDepth(7, random)
    count
  }

  private def buildTreeDepth(depth: Int, random: Random): AnyRef = {
    count += 1
    if (depth == 1) {
      new Array[AnyRef](random.next() % 10 + 1)
    } else {
      Array.fill[AnyRef](4)(buildTreeDepth(depth - 1, random))
    }
  }

  override def verifyResult(result: Any): Boolean = 5461 == result.asInstanceOf[Int]
}

object Towers {
  private final class TowersDisk(val size: Int) {
    var next: TowersDisk = null
  }
}

final class Towers extends Benchmark {
  import Towers.TowersDisk

  private var piles: Array[TowersDisk] = null
  private var movesDone = 0

  private def pushDisk(disk: TowersDisk, pile: Int): Unit = {
    val top = piles(pile)
    if (top != null && disk.size >= top.size) {
      throw new RuntimeException("Cannot put a big disk on a smaller one")
    }
    disk.next = top
    piles(pile) = disk
  }

  private def popDiskFrom(pile: Int): TowersDisk = {
    val top = piles(pile)
    if (top == null) {
      throw new RuntimeException("Attempting to remove a disk from an empty pile")
    }
    piles(pile) = top.next
    top.next = null
    top
  }

  private def moveTopDisk(fromPile: Int, toPile: Int): Unit = {
    pushDisk(popDiskFrom(fromPile), toPile)
    movesDone += 1
  }

  private def buildTowerAt(pile: Int, disks: Int): Unit = {
    var i = disks
    while (i >= 0) {
      pushDisk(new TowersDisk(i), pile)
      i -= 1
    }
  }

  private def moveDisks(disks: Int, fromPile: Int, toPile: Int): Unit = {
    if (disks == 1) {
      moveTopDisk(fromPile, toPile)
    } else {
      val otherPile = (3 - fromPile) - toPile
      moveDisks(disks - 1, fromPile, otherPile)
      moveTopDisk(fromPile, toPile)
      moveDisks(disks - 1, otherPile, toPile)
    }
  }

  override def benchmark(): Any = {
    piles = new Array[TowersDisk](3)
    buildTowerAt(0, 13)
    movesDone = 0
    moveDisks(13, 0, 1)
    movesDone
  }

  override def verifyResult(result: Any): Boolean = 8191 == result.asInstanceOf[Int]
}
