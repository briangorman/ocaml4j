// Port of Are We Fast Yet's Havlak (benchmarks/Java/src/Havlak.java and havlak/), Havlak's loop
// recognition algorithm, from Robert Hundt's "Loop Recognition in C++/Java/Go/Scala"
// (Copyright 2011 Google Inc., Apache License 2.0; see ../LICENSE).
package awfy

import awfy.som.{CustomHash, IdentityDictionary, IdentitySet, Set, Vector}

package havlak {
  final class BasicBlock(private val name: Int) extends CustomHash {
    val inEdges = new Vector[BasicBlock](2)
    val outEdges = new Vector[BasicBlock](2)

    def getNumPred: Int = inEdges.size()
    def addOutEdge(to: BasicBlock): Unit = outEdges.append(to)
    def addInEdge(from: BasicBlock): Unit = inEdges.append(from)
    override def customHash(): Int = name
  }

  final class BasicBlockEdge(cfg: ControlFlowGraph, fromName: Int, toName: Int) {
    private val from = cfg.createNode(fromName)
    private val to = cfg.createNode(toName)
    from.addOutEdge(to)
    to.addInEdge(from)
    cfg.addEdge(this)
  }

  final class ControlFlowGraph {
    private val basicBlockMap = new Vector[BasicBlock]()
    private var startNode: BasicBlock = null
    private val edgeList = new Vector[BasicBlockEdge]()

    def createNode(name: Int): BasicBlock = {
      var node: BasicBlock = null
      if (basicBlockMap.at(name) != null) {
        node = basicBlockMap.at(name)
      } else {
        node = new BasicBlock(name)
        basicBlockMap.atPut(name, node)
      }
      if (getNumNodes == 1) {
        startNode = node
      }
      node
    }

    def addEdge(edge: BasicBlockEdge): Unit = edgeList.append(edge)
    def getNumNodes: Int = basicBlockMap.size()
    def getStartBasicBlock: BasicBlock = startNode
    def getBasicBlocks: Vector[BasicBlock] = basicBlockMap
  }

  final class SimpleLoop(bb: BasicBlock, private val isReducible: Boolean) {
    private val basicBlocks = new IdentitySet[BasicBlock]()
    val children = new IdentitySet[SimpleLoop]()
    var parent: SimpleLoop = null
    private val header = bb
    var isRoot = false
    private var nestingLevel = 0
    var counter = 0
    var depthLevel = 0

    if (bb != null) {
      basicBlocks.add(bb)
    }

    def addNode(bb: BasicBlock): Unit = basicBlocks.add(bb)
    private def addChildLoop(loop: SimpleLoop): Unit = children.add(loop)

    def setParent(parent: SimpleLoop): Unit = {
      this.parent = parent
      this.parent.addChildLoop(this)
    }

    def getNestingLevel: Int = nestingLevel

    def setNestingLevel(level: Int): Unit = {
      nestingLevel = level
      if (level == 0) {
        isRoot = true
      }
    }
  }

  final class LoopStructureGraph {
    private var loopCounter = 0
    private val loops = new Vector[SimpleLoop]()
    private val root = new SimpleLoop(null, true)
    root.setNestingLevel(0)
    root.counter = loopCounter
    loopCounter += 1
    loops.append(root)

    def createNewLoop(bb: BasicBlock, isReducible: Boolean): SimpleLoop = {
      val loop = new SimpleLoop(bb, isReducible)
      loop.counter = loopCounter
      loopCounter += 1
      loops.append(loop)
      loop
    }

    def calculateNestingLevel(): Unit = {
      loops.forEach { liter =>
        if (!liter.isRoot) {
          if (liter.parent == null) {
            liter.setParent(root)
          }
        }
      }
      calculateNestingLevelRec(root, 0)
    }

    private def calculateNestingLevelRec(loop: SimpleLoop, depth: Int): Unit = {
      loop.depthLevel = depth
      loop.children.forEach { liter =>
        calculateNestingLevelRec(liter, depth + 1)
        loop.setNestingLevel(Math.max(loop.getNestingLevel, 1 + liter.getNestingLevel))
      }
    }

    def getNumLoops: Int = loops.size()
  }

  final class UnionFindNode {
    private var parent: UnionFindNode = null
    private var bb: BasicBlock = null
    private var loop: SimpleLoop = null
    private var dfsNumber = 0

    def initNode(bb: BasicBlock, dfsNumber: Int): Unit = {
      this.parent = this
      this.bb = bb
      this.dfsNumber = dfsNumber
      this.loop = null
    }

    def findSet(): UnionFindNode = {
      val nodeList = new Vector[UnionFindNode]()
      var node = this
      while (node ne node.parent) {
        if (node.parent ne node.parent.parent) {
          nodeList.append(node)
        }
        node = node.parent
      }
      nodeList.forEach(iter => iter.union(parent))
      node
    }

    def union(basicBlock: UnionFindNode): Unit = parent = basicBlock
    def getBb: BasicBlock = bb
    def getLoop: SimpleLoop = loop
    def getDfsNumber: Int = dfsNumber
    def setLoop(loop: SimpleLoop): Unit = this.loop = loop
  }

  enum BasicBlockClass {
    case BB_TOP, BB_NONHEADER, BB_REDUCIBLE, BB_SELF, BB_IRREDUCIBLE, BB_DEAD, BB_LAST
  }

  object HavlakLoopFinder {
    private final val UNVISITED = Integer.MAX_VALUE
    private final val MAXNONBACKPREDS = 32 * 1024
  }

  final class HavlakLoopFinder(cfg: ControlFlowGraph, lsg: LoopStructureGraph) {
    import HavlakLoopFinder.*
    import BasicBlockClass.*

    private val nonBackPreds = new Vector[Set[Integer]]()
    private val backPreds = new Vector[Vector[Integer]]()
    private val number = new IdentityDictionary[BasicBlock, Integer]()
    private var maxSize = 0
    private var header: Array[Int] = null
    private var type_ : Array[BasicBlockClass] = null
    private var last: Array[Int] = null
    private var nodes: Array[UnionFindNode] = null

    private def isAncestor(w: Int, v: Int): Boolean = w <= v && v <= last(w)

    private def doDFS(currentNode: BasicBlock, current: Int): Int = {
      nodes(current).initNode(currentNode, current)
      number.atPut(currentNode, current)
      var lastId = current
      val outerBlocks = currentNode.outEdges
      var i = 0
      while (i < outerBlocks.size()) {
        val target = outerBlocks.at(i)
        if (number.at(target) == UNVISITED) {
          lastId = doDFS(target, lastId + 1)
        }
        i += 1
      }
      last(current) = lastId
      lastId
    }

    private def initAllNodes(): Unit = {
      cfg.getBasicBlocks.forEach(bb => number.atPut(bb, UNVISITED))
      doDFS(cfg.getStartBasicBlock, 0)
    }

    private def identifyEdges(size: Int): Unit = {
      var w = 0
      while (w < size) {
        header(w) = 0
        type_(w) = BB_NONHEADER
        val nodeW = nodes(w).getBb
        if (nodeW == null) {
          type_(w) = BB_DEAD
        } else {
          processEdges(nodeW, w)
        }
        w += 1
      }
    }

    private def processEdges(nodeW: BasicBlock, w: Int): Unit = {
      if (nodeW.getNumPred > 0) {
        nodeW.inEdges.forEach { nodeV =>
          val v: Int = number.at(nodeV)
          if (v != UNVISITED) {
            if (isAncestor(w, v)) {
              backPreds.at(w).append(v)
            } else {
              nonBackPreds.at(w).add(v)
            }
          }
        }
      }
    }

    def findLoops(): Unit = {
      if (cfg.getStartBasicBlock == null) {
        return
      }
      val size = cfg.getNumNodes
      nonBackPreds.removeAll()
      backPreds.removeAll()
      number.removeAll()
      if (size > maxSize) {
        header = new Array[Int](size)
        type_ = new Array[BasicBlockClass](size)
        last = new Array[Int](size)
        nodes = new Array[UnionFindNode](size)
        maxSize = size
      }
      var i = 0
      while (i < size) {
        nonBackPreds.append(new Set[Integer]())
        backPreds.append(new Vector[Integer]())
        nodes(i) = new UnionFindNode()
        i += 1
      }
      initAllNodes()
      identifyEdges(size)
      header(0) = 0
      var w = size - 1
      while (w >= 0) {
        val nodePool = new Vector[UnionFindNode]()
        val nodeW = nodes(w).getBb
        if (nodeW != null) {
          stepD(w, nodePool)
          val workList = new Vector[UnionFindNode]()
          nodePool.forEach(niter => workList.append(niter))
          if (nodePool.size() != 0) {
            type_(w) = BB_REDUCIBLE
          }
          while (!workList.isEmpty) {
            val x = workList.removeFirst()
            val nonBackSize = nonBackPreds.at(x.getDfsNumber).size()
            if (nonBackSize > MAXNONBACKPREDS) {
              return
            }
            stepEProcessNonBackPreds(w, nodePool, workList, x)
          }
          if (nodePool.size() > 0 || type_(w) == BB_SELF) {
            val loop = lsg.createNewLoop(nodeW, type_(w) != BB_IRREDUCIBLE)
            setLoopAttributes(w, nodePool, loop)
          }
        }
        w -= 1
      }
    }

    private def stepEProcessNonBackPreds(w: Int, nodePool: Vector[UnionFindNode], workList: Vector[UnionFindNode],
        x: UnionFindNode): Unit = {
      nonBackPreds.at(x.getDfsNumber).forEach { iter =>
        val y = nodes(iter)
        val ydash = y.findSet()
        if (!isAncestor(w, ydash.getDfsNumber)) {
          type_(w) = BB_IRREDUCIBLE
          nonBackPreds.at(w).add(ydash.getDfsNumber)
        } else {
          if (ydash.getDfsNumber != w) {
            if (!nodePool.hasSome(e => e eq ydash)) {
              workList.append(ydash)
              nodePool.append(ydash)
            }
          }
        }
      }
    }

    private def setLoopAttributes(w: Int, nodePool: Vector[UnionFindNode], loop: SimpleLoop): Unit = {
      nodes(w).setLoop(loop)
      nodePool.forEach { node =>
        header(node.getDfsNumber) = w
        node.union(nodes(w))
        if (node.getLoop != null) {
          node.getLoop.setParent(loop)
        } else {
          loop.addNode(node.getBb)
        }
      }
    }

    private def stepD(w: Int, nodePool: Vector[UnionFindNode]): Unit = {
      backPreds.at(w).forEach { v =>
        if (v != w) {
          nodePool.append(nodes(v).findSet())
        } else {
          type_(w) = BB_SELF
        }
      }
    }
  }

  final class LoopTesterApp {
    private val cfg = new ControlFlowGraph()
    private val lsg = new LoopStructureGraph()
    cfg.createNode(0)

    private def buildDiamond(start: Int): Int = {
      val bb0 = start
      new BasicBlockEdge(cfg, bb0, bb0 + 1)
      new BasicBlockEdge(cfg, bb0, bb0 + 2)
      new BasicBlockEdge(cfg, bb0 + 1, bb0 + 3)
      new BasicBlockEdge(cfg, bb0 + 2, bb0 + 3)
      bb0 + 3
    }

    private def buildConnect(start: Int, end: Int): Unit = new BasicBlockEdge(cfg, start, end)

    private def buildStraight(start: Int, n: Int): Int = {
      var i = 0
      while (i < n) {
        buildConnect(start + i, start + i + 1)
        i += 1
      }
      start + n
    }

    private def buildBaseLoop(from: Int): Int = {
      val header = buildStraight(from, 1)
      val diamond1 = buildDiamond(header)
      val d11 = buildStraight(diamond1, 1)
      val diamond2 = buildDiamond(d11)
      var footer = buildStraight(diamond2, 1)
      buildConnect(diamond2, d11)
      buildConnect(diamond1, header)
      buildConnect(footer, from)
      footer = buildStraight(footer, 1)
      footer
    }

    def main(numDummyLoops: Int, findLoopIterations: Int, parLoops: Int, pparLoops: Int, ppparLoops: Int): Array[Int] = {
      constructSimpleCFG()
      addDummyLoops(numDummyLoops)
      constructCFG(parLoops, pparLoops, ppparLoops)
      findLoops(lsg)
      var i = 0
      while (i < findLoopIterations) {
        findLoops(new LoopStructureGraph())
        i += 1
      }
      lsg.calculateNestingLevel()
      Array(lsg.getNumLoops, cfg.getNumNodes)
    }

    private def constructCFG(parLoops: Int, pparLoops: Int, ppparLoops: Int): Unit = {
      var n = 2
      var parlooptrees = 0
      while (parlooptrees < parLoops) {
        cfg.createNode(n + 1)
        buildConnect(2, n + 1)
        n += 1
        var i = 0
        while (i < pparLoops) {
          val top = n
          n = buildStraight(n, 1)
          var j = 0
          while (j < ppparLoops) {
            n = buildBaseLoop(n)
            j += 1
          }
          val bottom = buildStraight(n, 1)
          buildConnect(n, top)
          n = bottom
          i += 1
        }
        buildConnect(n, 1)
        parlooptrees += 1
      }
    }

    private def addDummyLoops(numDummyLoops: Int): Unit = {
      var dummyloop = 0
      while (dummyloop < numDummyLoops) {
        findLoops(lsg)
        dummyloop += 1
      }
    }

    private def findLoops(loopStructure: LoopStructureGraph): Unit = {
      val finder = new HavlakLoopFinder(cfg, loopStructure)
      finder.findLoops()
    }

    private def constructSimpleCFG(): Unit = {
      cfg.createNode(0)
      buildBaseLoop(0)
      cfg.createNode(1)
      new BasicBlockEdge(cfg, 0, 2)
    }
  }
}

final class Havlak extends Benchmark {
  override def innerBenchmarkLoop(innerIterations: Int): Boolean =
    verifyResult(new havlak.LoopTesterApp().main(innerIterations, 50, 10, 10, 5), innerIterations)

  private def verifyResult(r: Array[Int], innerIterations: Int): Boolean = innerIterations match {
    case 15000 => r(0) == 46602 && r(1) == 5213
    case 1500  => r(0) == 6102 && r(1) == 5213
    case 150   => r(0) == 2052 && r(1) == 5213
    case 15    => r(0) == 1647 && r(1) == 5213
    case 1     => r(0) == 1605 && r(1) == 5213
    case _ =>
      println(s"No verification result for $innerIterations found")
      println(s"Result is: ${r(0)}, ${r(1)}")
      false
  }

  override def benchmark(): Any = throw new RuntimeException("Should never be reached")
  override def verifyResult(result: Any): Boolean = throw new RuntimeException("Should never be reached")
}
