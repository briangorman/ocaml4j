// Port of Are We Fast Yet's DeltaBlue (benchmarks/Java/src/DeltaBlue.java and deltablue/),
// derived from Mario Wolczko's Smalltalk version of the DeltaBlue constraint solver; see
// ../LICENSE.
package awfy

import awfy.som.{CustomHash, IdentityDictionary, Vector}

package deltablue {
  enum Direction {
    case FORWARD, BACKWARD
  }

  final class Sym(private val hash: Int) extends CustomHash {
    override def customHash(): Int = hash
  }

  object Strength {
    final val ABSOLUTE_STRONGEST = new Sym(0)
    final val REQUIRED = new Sym(1)
    final val STRONG_PREFERRED = new Sym(2)
    final val PREFERRED = new Sym(3)
    final val STRONG_DEFAULT = new Sym(4)
    final val DEFAULT = new Sym(5)
    final val WEAK_DEFAULT = new Sym(6)
    final val ABSOLUTE_WEAKEST = new Sym(7)

    private val strengthTable: IdentityDictionary[Sym, Integer] = {
      val t = new IdentityDictionary[Sym, Integer]()
      t.atPut(ABSOLUTE_STRONGEST, -10000)
      t.atPut(REQUIRED, -800)
      t.atPut(STRONG_PREFERRED, -600)
      t.atPut(PREFERRED, -400)
      t.atPut(STRONG_DEFAULT, -200)
      t.atPut(DEFAULT, 0)
      t.atPut(WEAK_DEFAULT, 500)
      t.atPut(ABSOLUTE_WEAKEST, 10000)
      t
    }

    private val strengthConstant: IdentityDictionary[Sym, Strength] = {
      val c = new IdentityDictionary[Sym, Strength]()
      strengthTable.getKeys().forEach(key => c.atPut(key, new Strength(key, strengthTable.at(key))))
      c
    }

    val absoluteWeakest: Strength = of(ABSOLUTE_WEAKEST)
    val required: Strength = of(REQUIRED)

    def of(strength: Sym): Strength = strengthConstant.at(strength)
  }

  final class Strength(private val symbolicValue: Sym, val arithmeticValue: Int) {
    def sameAs(s: Strength): Boolean = arithmeticValue == s.arithmeticValue
    def stronger(s: Strength): Boolean = arithmeticValue < s.arithmeticValue
    def weaker(s: Strength): Boolean = arithmeticValue > s.arithmeticValue
    def strongest(s: Strength): Strength = if (s.stronger(this)) s else this
    def weakest(s: Strength): Strength = if (s.weaker(this)) s else this
  }

  object Variable {
    def value(aValue: Int): Variable = {
      val v = new Variable()
      v.value = aValue
      v
    }
  }

  final class Variable {
    var value = 0
    val constraints = new Vector[AbstractConstraint](2)
    var determinedBy: AbstractConstraint = null
    var mark = 0
    var walkStrength: Strength = Strength.absoluteWeakest
    var stay = true

    def addConstraint(c: AbstractConstraint): Unit = constraints.append(c)

    def removeConstraint(c: AbstractConstraint): Unit = {
      constraints.remove(c)
      if (determinedBy eq c) {
        determinedBy = null
      }
    }
  }

  abstract class AbstractConstraint(strengthSym: Sym) {
    val strength: Strength = Strength.of(strengthSym)

    def isInput: Boolean = false
    def isSatisfied: Boolean

    protected def addConstraint(planner: Planner): Unit = {
      addToGraph()
      planner.incrementalAdd(this)
    }

    def addToGraph(): Unit

    def destroyConstraint(planner: Planner): Unit = {
      if (isSatisfied) {
        planner.incrementalRemove(this)
      }
      removeFromGraph()
    }

    def removeFromGraph(): Unit
    protected def chooseMethod(mark: Int): Direction
    def execute(): Unit
    def inputsDo(fn: Variable => Unit): Unit
    def inputsHasOne(fn: Variable => Boolean): Boolean

    def inputsKnown(mark: Int): Boolean =
      !inputsHasOne(v => !(v.mark == mark || v.stay || v.determinedBy == null))

    def markUnsatisfied(): Unit
    def getOutput: Variable
    def recalculate(): Unit

    def satisfy(mark: Int, planner: Planner): AbstractConstraint = {
      var overridden: AbstractConstraint = null
      chooseMethod(mark)
      if (isSatisfied) {
        inputsDo(in => in.mark = mark)
        val out = getOutput
        overridden = out.determinedBy
        if (overridden != null) {
          overridden.markUnsatisfied()
        }
        out.determinedBy = this
        if (!planner.addPropagate(this, mark)) {
          throw new RuntimeException("Cycle encountered")
        }
        out.mark = mark
      } else {
        overridden = null
        if (strength.sameAs(Strength.required)) {
          throw new RuntimeException("Could not satisfy a required constraint")
        }
      }
      overridden
    }
  }

  abstract class UnaryConstraint(protected val output: Variable, sym: Sym, planner: Planner)
      extends AbstractConstraint(sym) {
    protected var satisfied = false

    addConstraint(planner)

    override def isSatisfied: Boolean = satisfied

    override def addToGraph(): Unit = {
      output.addConstraint(this)
      satisfied = false
    }

    override def removeFromGraph(): Unit = {
      if (output != null) {
        output.removeConstraint(this)
      }
      satisfied = false
    }

    override protected def chooseMethod(mark: Int): Direction = {
      satisfied = output.mark != mark && strength.stronger(output.walkStrength)
      null
    }

    override def inputsDo(fn: Variable => Unit): Unit = ()
    override def inputsHasOne(fn: Variable => Boolean): Boolean = false
    override def markUnsatisfied(): Unit = satisfied = false
    override def getOutput: Variable = output

    override def recalculate(): Unit = {
      output.walkStrength = strength
      output.stay = !isInput
      if (output.stay) {
        execute()
      }
    }
  }

  final class EditConstraint(v: Variable, sym: Sym, planner: Planner) extends UnaryConstraint(v, sym, planner) {
    override def isInput: Boolean = true
    override def execute(): Unit = ()
  }

  final class StayConstraint(v: Variable, sym: Sym, planner: Planner) extends UnaryConstraint(v, sym, planner) {
    override def execute(): Unit = ()
  }

  abstract class BinaryConstraint(protected val v1: Variable, protected val v2: Variable, sym: Sym)
      extends AbstractConstraint(sym) {
    protected var direction: Direction = null

    override def isSatisfied: Boolean = direction != null

    override def addToGraph(): Unit = {
      v1.addConstraint(this)
      v2.addConstraint(this)
      direction = null
    }

    override def removeFromGraph(): Unit = {
      if (v1 != null) {
        v1.removeConstraint(this)
      }
      if (v2 != null) {
        v2.removeConstraint(this)
      }
      direction = null
    }

    override protected def chooseMethod(mark: Int): Direction = {
      if (v1.mark == mark) {
        direction =
          if (v2.mark != mark && strength.stronger(v2.walkStrength)) Direction.FORWARD else null
        return direction
      }
      if (v2.mark == mark) {
        direction =
          if (v1.mark != mark && strength.stronger(v1.walkStrength)) Direction.BACKWARD else null
        return direction
      }
      if (v1.walkStrength.weaker(v2.walkStrength)) {
        direction = if (strength.stronger(v1.walkStrength)) Direction.BACKWARD else null
      } else {
        direction = if (strength.stronger(v2.walkStrength)) Direction.FORWARD else null
      }
      direction
    }

    override def inputsDo(fn: Variable => Unit): Unit =
      if (direction == Direction.FORWARD) fn(v1) else fn(v2)

    override def inputsHasOne(fn: Variable => Boolean): Boolean =
      if (direction == Direction.FORWARD) fn(v1) else fn(v2)

    override def markUnsatisfied(): Unit = direction = null

    override def getOutput: Variable = if (direction == Direction.FORWARD) v2 else v1

    override def recalculate(): Unit = {
      var in: Variable = null
      var out: Variable = null
      if (direction == Direction.FORWARD) {
        in = v1; out = v2
      } else {
        in = v2; out = v1
      }
      out.walkStrength = strength.weakest(in.walkStrength)
      out.stay = in.stay
      if (out.stay) {
        execute()
      }
    }
  }

  final class EqualityConstraint(var1: Variable, var2: Variable, sym: Sym, planner: Planner)
      extends BinaryConstraint(var1, var2, sym) {
    addConstraint(planner)

    override def execute(): Unit =
      if (direction == Direction.FORWARD) v2.value = v1.value else v1.value = v2.value
  }

  final class ScaleConstraint(src: Variable, private val scale: Variable, private val offset: Variable, dest: Variable,
      sym: Sym, planner: Planner) extends BinaryConstraint(src, dest, sym) {
    addConstraint(planner)

    override def addToGraph(): Unit = {
      v1.addConstraint(this)
      v2.addConstraint(this)
      scale.addConstraint(this)
      offset.addConstraint(this)
      direction = null
    }

    override def removeFromGraph(): Unit = {
      if (v1 != null) { v1.removeConstraint(this) }
      if (v2 != null) { v2.removeConstraint(this) }
      if (scale != null) { scale.removeConstraint(this) }
      if (offset != null) { offset.removeConstraint(this) }
      direction = null
    }

    override def execute(): Unit =
      if (direction == Direction.FORWARD) v2.value = v1.value * scale.value + offset.value
      else v1.value = (v2.value - offset.value) / scale.value

    override def inputsDo(fn: Variable => Unit): Unit = {
      if (direction == Direction.FORWARD) {
        fn(v1)
        fn(scale)
        fn(offset)
      } else {
        fn(v2)
        fn(scale)
        fn(offset)
      }
    }

    override def recalculate(): Unit = {
      var in: Variable = null
      var out: Variable = null
      if (direction == Direction.FORWARD) {
        in = v1; out = v2
      } else {
        in = v2; out = v1
      }
      out.walkStrength = strength.weakest(in.walkStrength)
      out.stay = in.stay && scale.stay && offset.stay
      if (out.stay) {
        execute()
      }
    }
  }

  final class Plan extends Vector[AbstractConstraint](15) {
    def execute(): Unit = forEach(c => c.execute())
  }

  object Planner {
    def chainTest(n: Int): Unit = {
      val planner = new Planner()
      val vars = Array.fill(n + 1)(new Variable())
      var i = 0
      while (i < n) {
        new EqualityConstraint(vars(i), vars(i + 1), Strength.REQUIRED, planner)
        i += 1
      }
      new StayConstraint(vars(n), Strength.STRONG_DEFAULT, planner)
      val editC = new EditConstraint(vars(0), Strength.PREFERRED, planner)
      val editV = Vector.`with`[AbstractConstraint](editC)
      val plan = planner.extractPlanFromConstraints(editV)
      i = 0
      while (i < 100) {
        vars(0).value = i
        plan.execute()
        if (vars(n).value != i) {
          throw new RuntimeException("Chain test failed!")
        }
        i += 1
      }
      editC.destroyConstraint(planner)
    }

    def projectionTest(n: Int): Unit = {
      val planner = new Planner()
      val dests = new Vector[Variable]()
      val scale = Variable.value(10)
      val offset = Variable.value(1000)
      var src: Variable = null
      var dst: Variable = null
      var i = 1
      while (i <= n) {
        src = Variable.value(i)
        dst = Variable.value(i)
        dests.append(dst)
        new StayConstraint(src, Strength.DEFAULT, planner)
        new ScaleConstraint(src, scale, offset, dst, Strength.REQUIRED, planner)
        i += 1
      }
      planner.change(src, 17)
      if (dst.value != 1170) {
        throw new RuntimeException("Projection test 1 failed!")
      }
      planner.change(dst, 1050)
      if (src.value != 5) {
        throw new RuntimeException("Projection test 2 failed!")
      }
      planner.change(scale, 5)
      i = 0
      while (i < n - 1) {
        if (dests.at(i).value != (i + 1) * 5 + 1000) {
          throw new RuntimeException("Projection test 3 failed!")
        }
        i += 1
      }
      planner.change(offset, 2000)
      i = 0
      while (i < n - 1) {
        if (dests.at(i).value != (i + 1) * 5 + 2000) {
          throw new RuntimeException("Projection test 4 failed!")
        }
        i += 1
      }
    }
  }

  final class Planner {
    private var currentMark = 1

    def incrementalAdd(c: AbstractConstraint): Unit = {
      val mark = newMark()
      var overridden = c.satisfy(mark, this)
      while (overridden != null) {
        overridden = overridden.satisfy(mark, this)
      }
    }

    def incrementalRemove(c: AbstractConstraint): Unit = {
      val out = c.getOutput
      c.markUnsatisfied()
      c.removeFromGraph()
      val unsatisfied = removePropagateFrom(out)
      unsatisfied.forEach(u => incrementalAdd(u))
    }

    def extractPlanFromConstraints(constraints: Vector[AbstractConstraint]): Plan = {
      val sources = new Vector[AbstractConstraint]()
      constraints.forEach { c =>
        if (c.isInput && c.isSatisfied) {
          sources.append(c)
        }
      }
      makePlan(sources)
    }

    private def makePlan(sources: Vector[AbstractConstraint]): Plan = {
      val mark = newMark()
      val plan = new Plan()
      val todo = sources
      while (!todo.isEmpty) {
        val c = todo.removeFirst()
        if (c.getOutput.mark != mark && c.inputsKnown(mark)) {
          plan.append(c)
          c.getOutput.mark = mark
          addConstraintsConsumingTo(c.getOutput, todo)
        }
      }
      plan
    }

    def propagateFrom(v: Variable): Unit = {
      val todo = new Vector[AbstractConstraint]()
      addConstraintsConsumingTo(v, todo)
      while (!todo.isEmpty) {
        val c = todo.removeFirst()
        c.execute()
        addConstraintsConsumingTo(c.getOutput, todo)
      }
    }

    private def addConstraintsConsumingTo(v: Variable, coll: Vector[AbstractConstraint]): Unit = {
      val determiningC = v.determinedBy
      v.constraints.forEach { c =>
        if ((c ne determiningC) && c.isSatisfied) {
          coll.append(c)
        }
      }
    }

    def addPropagate(c: AbstractConstraint, mark: Int): Boolean = {
      val todo = Vector.`with`(c)
      while (!todo.isEmpty) {
        val d = todo.removeFirst()
        if (d.getOutput.mark == mark) {
          incrementalRemove(c)
          return false
        }
        d.recalculate()
        addConstraintsConsumingTo(d.getOutput, todo)
      }
      true
    }

    private def change(v: Variable, newValue: Int): Unit = {
      val editC = new EditConstraint(v, Strength.PREFERRED, this)
      val editV = Vector.`with`[AbstractConstraint](editC)
      val plan = extractPlanFromConstraints(editV)
      var i = 0
      while (i < 10) {
        v.value = newValue
        plan.execute()
        i += 1
      }
      editC.destroyConstraint(this)
    }

    private def constraintsConsuming(v: Variable, fn: AbstractConstraint => Unit): Unit = {
      val determiningC = v.determinedBy
      v.constraints.forEach { c =>
        if ((c ne determiningC) && c.isSatisfied) {
          fn(c)
        }
      }
    }

    private def newMark(): Int = {
      currentMark += 1
      currentMark
    }

    private def removePropagateFrom(out: Variable): Vector[AbstractConstraint] = {
      val unsatisfied = new Vector[AbstractConstraint]()
      out.determinedBy = null
      out.walkStrength = Strength.absoluteWeakest
      out.stay = true
      val todo = Vector.`with`(out)
      while (!todo.isEmpty) {
        val v = todo.removeFirst()
        v.constraints.forEach { c =>
          if (!c.isSatisfied) {
            unsatisfied.append(c)
          }
        }
        constraintsConsuming(v, { c =>
          c.recalculate()
          todo.append(c.getOutput)
        })
      }
      unsatisfied.sort((c1, c2) => if (c1.strength.stronger(c2.strength)) -1 else 1)
      unsatisfied
    }
  }
}

final class DeltaBlue extends Benchmark {
  override def innerBenchmarkLoop(innerIterations: Int): Boolean = {
    deltablue.Planner.chainTest(innerIterations)
    deltablue.Planner.projectionTest(innerIterations)
    true
  }

  override def benchmark(): Any = throw new UnsupportedOperationException("should never be reached")
  override def verifyResult(result: Any): Boolean = throw new UnsupportedOperationException("should never be reached")
}
