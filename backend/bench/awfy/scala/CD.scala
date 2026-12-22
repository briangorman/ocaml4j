// Port of Are We Fast Yet's CD (benchmarks/Java/src/CD.java and cd/; Copyright (c) 2001-2016
// Stefan Marr, MIT License, see ../LICENSE), a collision detector for aircraft, after the CDx
// benchmark.
package awfy

import awfy.som.Vector

package cd {
  object Constants {
    final val MIN_X = 0.0
    final val MIN_Y = 0.0
    final val MAX_X = 1000.0
    final val MAX_Y = 1000.0
    final val MIN_Z = 0.0
    final val MAX_Z = 10.0
    final val PROXIMITY_RADIUS = 1.0
    final val GOOD_VOXEL_SIZE = PROXIMITY_RADIUS * 2.0
  }

  final class Vector2D(val x: Double, val y: Double) extends Comparable[Vector2D] {
    def plus(other: Vector2D): Vector2D = new Vector2D(x + other.x, y + other.y)
    def minus(other: Vector2D): Vector2D = new Vector2D(x - other.x, y - other.y)

    override def compareTo(other: Vector2D): Int = {
      val result = Vector2D.compareNumbers(this.x, other.x)
      if (result != 0) {
        return result
      }
      Vector2D.compareNumbers(this.y, other.y)
    }
  }

  object Vector2D {
    private def compareNumbers(a: Double, b: Double): Int = {
      if (a == b) {
        return 0
      }
      if (a < b) {
        return -1
      }
      if (a > b) {
        return 1
      }
      if (a == a) {
        return 1
      }
      -1
    }
  }

  final class Vector3D(val x: Double, val y: Double, val z: Double) {
    def plus(other: Vector3D): Vector3D = new Vector3D(x + other.x, y + other.y, z + other.z)
    def minus(other: Vector3D): Vector3D = new Vector3D(x - other.x, y - other.y, z - other.z)
    def dot(other: Vector3D): Double = x * other.x + y * other.y + z * other.z
    def squaredMagnitude(): Double = this.dot(this)
    def magnitude(): Double = Math.sqrt(squaredMagnitude())
    def times(amount: Double): Vector3D = new Vector3D(x * amount, y * amount, z * amount)
  }

  final class CallSign(private val value: Int) extends Comparable[CallSign] {
    override def compareTo(other: CallSign): Int =
      if (value == other.value) 0 else if (value < other.value) -1 else 1
  }

  final class Aircraft(val callsign: CallSign, val position: Vector3D)

  final class Collision(val aircraftA: CallSign, val aircraftB: CallSign, val position: Vector3D)

  final class Motion(val callsign: CallSign, val posOne: Vector3D, val posTwo: Vector3D) {
    private def delta(): Vector3D = posTwo.minus(this.posOne)

    def findIntersection(other: Motion): Vector3D = {
      val init1 = this.posOne
      val init2 = other.posOne
      val vec1 = delta()
      val vec2 = other.delta()
      val radius = Constants.PROXIMITY_RADIUS
      val a = vec2.minus(vec1).squaredMagnitude()
      if (a != 0.0) {
        val b = 2.0 * init1.minus(init2).dot(vec1.minus(vec2))
        val c = -radius * radius + init2.minus(init1).squaredMagnitude()
        val discr = b * b - 4.0 * a * c
        if (discr < 0.0) {
          return null
        }
        val v1 = (-b - Math.sqrt(discr)) / (2.0 * a)
        val v2 = (-b + Math.sqrt(discr)) / (2.0 * a)
        if (v1 <= v2 && ((v1 <= 1.0 && 1.0 <= v2) || (v1 <= 0.0 && 0.0 <= v2) || (0.0 <= v1 && v2 <= 1.0))) {
          val v = if (v1 <= 0.0) 0.0 else v1
          val result1 = init1.plus(vec1.times(v))
          val result2 = init2.plus(vec2.times(v))
          val result = result1.plus(result2).times(0.5)
          if (result.x >= Constants.MIN_X && result.x <= Constants.MAX_X &&
              result.y >= Constants.MIN_Y && result.y <= Constants.MAX_Y &&
              result.z >= Constants.MIN_Z && result.z <= Constants.MAX_Z) {
            return result
          }
        }
        return null
      }
      val dist = init2.minus(init1).magnitude()
      if (dist <= radius) {
        return init1.plus(init2).times(0.5)
      }
      null
    }
  }

  enum Color {
    case RED, BLACK
  }

  object RedBlackTree {
    import Color.*

    final class Node[K, V](val key: K, var value: V) {
      var left: Node[K, V] = null
      var right: Node[K, V] = null
      var parent: Node[K, V] = null
      var color: Color = RED

      def successor(): Node[K, V] = {
        var x = this
        if (x.right != null) {
          return treeMinimum(x.right)
        }
        var y = x.parent
        while (y != null && (x eq y.right)) {
          x = y
          y = y.parent
        }
        y
      }
    }

    def treeMinimum[K, V](x: Node[K, V]): Node[K, V] = {
      var current = x
      while (current.left != null) {
        current = current.left
      }
      current
    }

    final class Entry[K, V](val key: K, val value: V)

    final class InsertResult[K, V](val isNewEntry: Boolean, val newNode: Node[K, V], val oldValue: V)
  }

  final class RedBlackTree[K <: Comparable[K], V] {
    import RedBlackTree.*
    import Color.*

    private var root: Node[K, V] = null

    def put(key: K, value: V): V = {
      val insertionResult = treeInsert(key, value)
      if (!insertionResult.isNewEntry) {
        return insertionResult.oldValue
      }
      var x = insertionResult.newNode
      while ((x ne root) && x.parent.color == RED) {
        if (x.parent eq x.parent.parent.left) {
          val y = x.parent.parent.right
          if (y != null && y.color == RED) {
            x.parent.color = BLACK
            y.color = BLACK
            x.parent.parent.color = RED
            x = x.parent.parent
          } else {
            if (x eq x.parent.right) {
              x = x.parent
              leftRotate(x)
            }
            x.parent.color = BLACK
            x.parent.parent.color = RED
            rightRotate(x.parent.parent)
          }
        } else {
          val y = x.parent.parent.left
          if (y != null && y.color == RED) {
            x.parent.color = BLACK
            y.color = BLACK
            x.parent.parent.color = RED
            x = x.parent.parent
          } else {
            if (x eq x.parent.left) {
              x = x.parent
              rightRotate(x)
            }
            x.parent.color = BLACK
            x.parent.parent.color = RED
            leftRotate(x.parent.parent)
          }
        }
      }
      root.color = BLACK
      null.asInstanceOf[V]
    }

    def remove(key: K): V = {
      val z = findNode(key)
      if (z == null) {
        return null.asInstanceOf[V]
      }
      val y = if (z.left == null || z.right == null) z else z.successor()
      val x = if (y.left != null) y.left else y.right
      var xParent: Node[K, V] = null
      if (x != null) {
        x.parent = y.parent
        xParent = x.parent
      } else {
        xParent = y.parent
      }
      if (y.parent == null) {
        root = x
      } else if (y eq y.parent.left) {
        y.parent.left = x
      } else {
        y.parent.right = x
      }
      if (y ne z) {
        if (y.color == BLACK) {
          removeFixup(x, xParent)
        }
        y.parent = z.parent
        y.color = z.color
        y.left = z.left
        y.right = z.right
        if (z.left != null) {
          z.left.parent = y
        }
        if (z.right != null) {
          z.right.parent = y
        }
        if (z.parent != null) {
          if (z.parent.left eq z) {
            z.parent.left = y
          } else {
            z.parent.right = y
          }
        } else {
          root = y
        }
      } else if (y.color == BLACK) {
        removeFixup(x, xParent)
      }
      z.value
    }

    def get(key: K): V = {
      val node = findNode(key)
      if (node == null) null.asInstanceOf[V] else node.value
    }

    def forEach(fn: Entry[K, V] => Unit): Unit = {
      if (root == null) {
        return
      }
      var current = treeMinimum(root)
      while (current != null) {
        fn(new Entry(current.key, current.value))
        current = current.successor()
      }
    }

    private def findNode(key: K): Node[K, V] = {
      var current = root
      while (current != null) {
        val comparisonResult = key.compareTo(current.key)
        if (comparisonResult == 0) {
          return current
        }
        if (comparisonResult < 0) {
          current = current.left
        } else {
          current = current.right
        }
      }
      null
    }

    private def treeInsert(key: K, value: V): InsertResult[K, V] = {
      var y: Node[K, V] = null
      var x = root
      while (x != null) {
        y = x
        val comparisonResult = key.compareTo(x.key)
        if (comparisonResult < 0) {
          x = x.left
        } else if (comparisonResult > 0) {
          x = x.right
        } else {
          val oldValue = x.value
          x.value = value
          return new InsertResult(false, null, oldValue)
        }
      }
      val z = new Node[K, V](key, value)
      z.parent = y
      if (y == null) {
        root = z
      } else if (key.compareTo(y.key) < 0) {
        y.left = z
      } else {
        y.right = z
      }
      new InsertResult(true, z, null.asInstanceOf[V])
    }

    private def leftRotate(x: Node[K, V]): Node[K, V] = {
      val y = x.right
      x.right = y.left
      if (y.left != null) {
        y.left.parent = x
      }
      y.parent = x.parent
      if (x.parent == null) {
        root = y
      } else if (x eq x.parent.left) {
        x.parent.left = y
      } else {
        x.parent.right = y
      }
      y.left = x
      x.parent = y
      y
    }

    private def rightRotate(y: Node[K, V]): Node[K, V] = {
      val x = y.left
      y.left = x.right
      if (x.right != null) {
        x.right.parent = y
      }
      x.parent = y.parent
      if (y.parent == null) {
        root = x
      } else if (y eq y.parent.left) {
        y.parent.left = x
      } else {
        y.parent.right = x
      }
      x.right = y
      y.parent = x
      x
    }

    private def removeFixup(x0: Node[K, V], xParent0: Node[K, V]): Unit = {
      var x = x0
      var xParent = xParent0
      while ((x ne root) && (x == null || x.color == BLACK)) {
        if (x eq xParent.left) {
          var w = xParent.right
          if (w.color == RED) {
            w.color = BLACK
            xParent.color = RED
            leftRotate(xParent)
            w = xParent.right
          }
          if ((w.left == null || w.left.color == BLACK) && (w.right == null || w.right.color == BLACK)) {
            w.color = RED
            x = xParent
            xParent = x.parent
          } else {
            if (w.right == null || w.right.color == BLACK) {
              w.left.color = BLACK
              w.color = RED
              rightRotate(w)
              w = xParent.right
            }
            w.color = xParent.color
            xParent.color = BLACK
            if (w.right != null) {
              w.right.color = BLACK
            }
            leftRotate(xParent)
            x = root
            xParent = x.parent
          }
        } else {
          var w = xParent.left
          if (w.color == RED) {
            w.color = BLACK
            xParent.color = RED
            rightRotate(xParent)
            w = xParent.left
          }
          if ((w.right == null || w.right.color == BLACK) && (w.left == null || w.left.color == BLACK)) {
            w.color = RED
            x = xParent
            xParent = x.parent
          } else {
            if (w.left == null || w.left.color == BLACK) {
              w.right.color = BLACK
              w.color = RED
              leftRotate(w)
              w = xParent.left
            }
            w.color = xParent.color
            xParent.color = BLACK
            if (w.left != null) {
              w.left.color = BLACK
            }
            rightRotate(xParent)
            x = root
            xParent = x.parent
          }
        }
      }
      if (x != null) {
        x.color = BLACK
      }
    }
  }

  object CollisionDetector {
    private val horizontal = new Vector2D(Constants.GOOD_VOXEL_SIZE, 0.0)
    private val vertical = new Vector2D(0.0, Constants.GOOD_VOXEL_SIZE)

    private def isInVoxel(voxel: Vector2D, motion: Motion): Boolean = {
      if (voxel.x > Constants.MAX_X || voxel.x < Constants.MIN_X || voxel.y > Constants.MAX_Y ||
          voxel.y < Constants.MIN_Y) {
        return false
      }
      val init = motion.posOne
      val fin = motion.posTwo
      val v_s = Constants.GOOD_VOXEL_SIZE
      val r = Constants.PROXIMITY_RADIUS / 2.0
      val v_x = voxel.x
      val x0 = init.x
      val xv = fin.x - init.x
      val v_y = voxel.y
      val y0 = init.y
      val yv = fin.y - init.y
      var low_x = (v_x - r - x0) / xv
      var high_x = (v_x + v_s + r - x0) / xv
      if (xv < 0.0) {
        val tmp = low_x
        low_x = high_x
        high_x = tmp
      }
      var low_y = (v_y - r - y0) / yv
      var high_y = (v_y + v_s + r - y0) / yv
      if (yv < 0.0) {
        val tmp = low_y
        low_y = high_y
        high_y = tmp
      }
      ((xv == 0.0 && v_x <= x0 + r && x0 - r <= v_x + v_s) ||
        (low_x <= 1.0 && 1.0 <= high_x) || (low_x <= 0.0 && 0.0 <= high_x) ||
        (0.0 <= low_x && high_x <= 1.0)) &&
      ((yv == 0.0 && v_y <= y0 + r && y0 - r <= v_y + v_s) ||
        ((low_y <= 1.0 && 1.0 <= high_y) || (low_y <= 0.0 && 0.0 <= high_y) ||
          (0.0 <= low_y && high_y <= 1.0))) &&
      (xv == 0.0 || yv == 0.0 ||
        (low_y <= high_x && high_x <= high_y) ||
        (low_y <= low_x && low_x <= high_y) ||
        (low_x <= low_y && high_y <= high_x))
    }

    private def putIntoMap(voxelMap: RedBlackTree[Vector2D, Vector[Motion]], voxel: Vector2D, motion: Motion): Unit = {
      var array = voxelMap.get(voxel)
      if (array == null) {
        array = new Vector[Motion]()
        voxelMap.put(voxel, array)
      }
      array.append(motion)
    }

    private def recurse(voxelMap: RedBlackTree[Vector2D, Vector[Motion]], seen: RedBlackTree[Vector2D, java.lang.Boolean],
        nextVoxel: Vector2D, motion: Motion): Unit = {
      if (!isInVoxel(nextVoxel, motion)) {
        return
      }
      if (seen.put(nextVoxel, java.lang.Boolean.TRUE) eq java.lang.Boolean.TRUE) {
        return
      }
      putIntoMap(voxelMap, nextVoxel, motion)
      recurse(voxelMap, seen, nextVoxel.minus(horizontal), motion)
      recurse(voxelMap, seen, nextVoxel.plus(horizontal), motion)
      recurse(voxelMap, seen, nextVoxel.minus(vertical), motion)
      recurse(voxelMap, seen, nextVoxel.plus(vertical), motion)
      recurse(voxelMap, seen, nextVoxel.minus(horizontal).minus(vertical), motion)
      recurse(voxelMap, seen, nextVoxel.minus(horizontal).plus(vertical), motion)
      recurse(voxelMap, seen, nextVoxel.plus(horizontal).minus(vertical), motion)
      recurse(voxelMap, seen, nextVoxel.plus(horizontal).plus(vertical), motion)
    }

    private def reduceCollisionSet(motions: Vector[Motion]): Vector[Vector[Motion]] = {
      val voxelMap = new RedBlackTree[Vector2D, Vector[Motion]]()
      motions.forEach(motion => drawMotionOnVoxelMap(voxelMap, motion))
      val result = new Vector[Vector[Motion]]()
      voxelMap.forEach { e =>
        if (e.value.size() > 1) {
          result.append(e.value)
        }
      }
      result
    }

    private def voxelHash(position: Vector3D): Vector2D = {
      val xDiv = (position.x / Constants.GOOD_VOXEL_SIZE).toInt
      val yDiv = (position.y / Constants.GOOD_VOXEL_SIZE).toInt
      var x = Constants.GOOD_VOXEL_SIZE * xDiv
      var y = Constants.GOOD_VOXEL_SIZE * yDiv
      if (position.x < 0) {
        x -= Constants.GOOD_VOXEL_SIZE
      }
      if (position.y < 0) {
        y -= Constants.GOOD_VOXEL_SIZE
      }
      new Vector2D(x, y)
    }

    private def drawMotionOnVoxelMap(voxelMap: RedBlackTree[Vector2D, Vector[Motion]], motion: Motion): Unit = {
      val seen = new RedBlackTree[Vector2D, java.lang.Boolean]()
      recurse(voxelMap, seen, voxelHash(motion.posOne), motion)
    }
  }

  final class CollisionDetector {
    private val state = new RedBlackTree[CallSign, Vector3D]()

    def handleNewFrame(frame: Vector[Aircraft]): Vector[Collision] = {
      val motions = new Vector[Motion]()
      val seen = new RedBlackTree[CallSign, java.lang.Boolean]()
      frame.forEach { aircraft =>
        var oldPosition = state.put(aircraft.callsign, aircraft.position)
        val newPosition = aircraft.position
        seen.put(aircraft.callsign, java.lang.Boolean.TRUE)
        if (oldPosition == null) {
          oldPosition = newPosition
        }
        motions.append(new Motion(aircraft.callsign, oldPosition, newPosition))
      }
      val toRemove = new Vector[CallSign]()
      state.forEach { e =>
        if (!seen.get(e.key).booleanValue()) {
          toRemove.append(e.key)
        }
      }
      toRemove.forEach(e => state.remove(e))
      val allReduced = CollisionDetector.reduceCollisionSet(motions)
      val collisions = new Vector[Collision]()
      allReduced.forEach { reduced =>
        var i = 0
        while (i < reduced.size()) {
          val motion1 = reduced.at(i)
          var j = i + 1
          while (j < reduced.size()) {
            val motion2 = reduced.at(j)
            val collision = motion1.findIntersection(motion2)
            if (collision != null) {
              collisions.append(new Collision(motion1.callsign, motion2.callsign, collision))
            }
            j += 1
          }
          i += 1
        }
      }
      collisions
    }
  }

  final class Simulator(numAircraft: Int) {
    private val aircraft = new Vector[CallSign]()
    for (i <- 0 until numAircraft) {
      aircraft.append(new CallSign(i))
    }

    def simulate(time: Double): Vector[Aircraft] = {
      val frame = new Vector[Aircraft]()
      var i = 0
      while (i < aircraft.size()) {
        frame.append(new Aircraft(aircraft.at(i), new Vector3D(time, Math.cos(time) * 2 + i * 3, 10)))
        frame.append(new Aircraft(aircraft.at(i + 1), new Vector3D(time, Math.sin(time) * 2 + i * 3, 10)))
        i += 2
      }
      frame
    }
  }
}

final class CD extends Benchmark {
  private def benchmark(numAircrafts: Int): Int = {
    val numFrames = 200
    val simulator = new cd.Simulator(numAircrafts)
    val detector = new cd.CollisionDetector()
    var actualCollisions = 0
    var i = 0
    while (i < numFrames) {
      val time = i / 10.0
      val collisions = detector.handleNewFrame(simulator.simulate(time))
      actualCollisions += collisions.size()
      i += 1
    }
    actualCollisions
  }

  override def innerBenchmarkLoop(innerIterations: Int): Boolean =
    verifyResult(benchmark(innerIterations), innerIterations)

  private def verifyResult(actualCollisions: Int, numAircrafts: Int): Boolean = numAircrafts match {
    case 1000 => actualCollisions == 14484
    case 500  => actualCollisions == 14484
    case 250  => actualCollisions == 10830
    case 200  => actualCollisions == 8655
    case 100  => actualCollisions == 4305
    case 10   => actualCollisions == 390
    case 2    => actualCollisions == 42
    case _ =>
      println(s"No verification result for $numAircrafts found")
      println(s"Result is: $actualCollisions")
      false
  }

  override def benchmark(): Any = throw new RuntimeException("Should never be reached")
  override def verifyResult(result: Any): Boolean = throw new RuntimeException("Should never be reached")
}
