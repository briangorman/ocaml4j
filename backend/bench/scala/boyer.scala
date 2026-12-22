// Port of tests/bench/suite/programs/boyer.ml from the OCaml 5.2.1 testsuite
// (LGPL-2.1 with the OCaml linking exception).
object boyer {
  private sealed trait Term
  private final case class Var(index: Int) extends Term
  private final case class Prop(head: String, args: List[Term]) extends Term
  private final case class Rule(left: Prop, right: Term)
  private final case class Bind(index: Int, value: Term)

  private def v(index: Int): Var = Var(index)
  private def p(head: String, args: Term*): Prop = Prop(head, args.toList)

  private def binding(index: Int, subst: List[Bind]): Option[Term] = subst match {
    case Bind(i, term) :: _ if i == index => Some(term)
    case _ :: rest => binding(index, rest)
    case Nil => None
  }

  private def substitute(subst: List[Bind], term: Term): Term = {
    def visit(current: Term): Term = current match {
      case Var(index) => binding(index, subst).getOrElse(term)
      case Prop(head, args) => Prop(head, args.map(visit))
    }
    visit(term)
  }

  private def unify(term: Term, pattern: Term, subst: List[Bind]): Option[List[Bind]] = pattern match {
    case Var(index) => binding(index, subst) match {
      case Some(value) => Option.when(value == term)(subst)
      case None => Some(Bind(index, term) :: subst)
    }
    case Prop(head, args) => term match {
      case Prop(other, operands) if head == other => unifyArgs(operands, args, subst)
      case _ => None
    }
  }

  private def unifyArgs(terms: List[Term], patterns: List[Term], subst: List[Bind]): Option[List[Bind]] =
    (terms, patterns) match {
      case (Nil, Nil) => Some(subst)
      case (term :: rest, pattern :: remaining) =>
        unify(term, pattern, subst) match {
          case Some(next) => unifyArgs(rest, remaining, next)
          case None => None
        }
      case _ => None
    }

  private def rewrite(term: Term): Term = term match {
    case variable: Var => variable
    case Prop(head, args) => rewriteWithRules(Prop(head, args.map(rewrite)), rules.getOrElse(head, Nil))
  }

  private def rewriteWithRules(term: Term, candidates: List[Rule]): Term = candidates match {
    case Nil => term
    case Rule(left, right) :: rest => unify(term, left, Nil) match {
      case Some(subst) => rewrite(substitute(subst, right))
      case None => rewriteWithRules(term, rest)
    }
  }

  private def known(term: Term, constant: String, assumptions: List[Term]): Boolean = term match {
    case Prop(head, _) if head == constant => true
    case _ => assumptions.contains(term)
  }

  private def tautology(term: Term, truths: List[Term], falsehoods: List[Term]): Boolean = {
    if (known(term, "true", truths)) true
    else if (known(term, "false", falsehoods)) false
    else term match {
      case Prop("if", test :: yes :: no :: Nil) =>
        if (known(test, "true", truths)) tautology(yes, truths, falsehoods)
        else if (known(test, "false", falsehoods)) tautology(no, truths, falsehoods)
        else tautology(yes, test :: truths, falsehoods) && tautology(no, truths, test :: falsehoods)
      case _ => false
    }
  }

  // The original lemma set, in insertion order.
  private val rules: Map[String, List[Rule]] = {
    val entries = List(
      Rule(p("compile", v(5)),
        p("reverse", p("codegen", p("optimize", v(5)), p("nil")))),
      Rule(p("eqp", v(23), v(24)),
        p("equal", p("fix", v(23)), p("fix", v(24)))),
      Rule(p("gt", v(23), v(24)),
        p("lt", v(24), v(23))),
      Rule(p("le", v(23), v(24)),
        p("ge", v(24), v(23))),
      Rule(p("ge", v(23), v(24)),
        p("le", v(24), v(23))),
      Rule(p("boolean", v(23)),
        p("or", p("equal", v(23), p("true")), p("equal", v(23), p("false")))),
      Rule(p("iff", v(23), v(24)),
        p("and", p("implies", v(23), v(24)), p("implies", v(24), v(23)))),
      Rule(p("even1", v(23)),
        p("if", p("zerop", v(23)), p("true"), p("odd", p("sub1", v(23))))),
      Rule(p("countps_", v(11), v(15)),
        p("countps_loop", v(11), v(15), p("zero"))),
      Rule(p("fact_", v(8)),
        p("fact_loop", v(8), p("one"))),
      Rule(p("reverse_", v(23)),
        p("reverse_loop", v(23), p("nil"))),
      Rule(p("divides", v(23), v(24)),
        p("zerop", p("remainder", v(24), v(23)))),
      Rule(p("assume_true", v(21), v(0)),
        p("cons", p("cons", v(21), p("true")), v(0))),
      Rule(p("assume_false", v(21), v(0)),
        p("cons", p("cons", v(21), p("false")), v(0))),
      Rule(p("tautology_checker", v(23)),
        p("tautologyp", p("normalize", v(23)), p("nil"))),
      Rule(p("falsify", v(23)),
        p("falsify1", p("normalize", v(23)), p("nil"))),
      Rule(p("prime", v(23)),
        p("and", p("not", p("zerop", v(23))), p("not", p("equal", v(23), p("add1", p("zero")))), p("prime1", v(23), p("sub1", v(23))))),
      Rule(p("and", v(15), v(16)),
        p("if", v(15), p("if", v(16), p("true"), p("false")), p("false"))),
      Rule(p("or", v(15), v(16)),
        p("if", v(15), p("true"), p("if", v(16), p("true"), p("false")), p("false"))),
      Rule(p("not", v(15)),
        p("if", v(15), p("false"), p("true"))),
      Rule(p("implies", v(15), v(16)),
        p("if", v(15), p("if", v(16), p("true"), p("false")), p("true"))),
      Rule(p("fix", v(23)),
        p("if", p("numberp", v(23)), v(23), p("zero"))),
      Rule(p("if", p("if", v(0), v(1), v(2)), v(3), v(4)),
        p("if", v(0), p("if", v(1), v(3), v(4)), p("if", v(2), v(3), v(4)))),
      Rule(p("zerop", v(23)),
        p("or", p("equal", v(23), p("zero")), p("not", p("numberp", v(23))))),
      Rule(p("plus", p("plus", v(23), v(24)), v(25)),
        p("plus", v(23), p("plus", v(24), v(25)))),
      Rule(p("equal", p("plus", v(0), v(1)), p("zero")),
        p("and", p("zerop", v(0)), p("zerop", v(1)))),
      Rule(p("difference", v(23), v(23)),
        p("zero")),
      Rule(p("equal", p("plus", v(0), v(1)), p("plus", v(0), v(2))),
        p("equal", p("fix", v(1)), p("fix", v(2)))),
      Rule(p("equal", p("zero"), p("difference", v(23), v(24))),
        p("not", p("gt", v(24), v(23)))),
      Rule(p("equal", v(23), p("difference", v(23), v(24))),
        p("and", p("numberp", v(23)), p("or", p("equal", v(23), p("zero")), p("zerop", v(24))))),
      Rule(p("meaning", p("plus_tree", p("append", v(23), v(24))), v(0)),
        p("plus", p("meaning", p("plus_tree", v(23)), v(0)), p("meaning", p("plus_tree", v(24)), v(0)))),
      Rule(p("meaning", p("plus_tree", p("plus_fringe", v(23))), v(0)),
        p("fix", p("meaning", v(23), v(0)))),
      Rule(p("append", p("append", v(23), v(24)), v(25)),
        p("append", v(23), p("append", v(24), v(25)))),
      Rule(p("reverse", p("append", v(0), v(1))),
        p("append", p("reverse", v(1)), p("reverse", v(0)))),
      Rule(p("times", v(23), p("plus", v(24), v(25))),
        p("plus", p("times", v(23), v(24)), p("times", v(23), v(25)))),
      Rule(p("times", p("times", v(23), v(24)), v(25)),
        p("times", v(23), p("times", v(24), v(25)))),
      Rule(p("equal", p("times", v(23), v(24)), p("zero")),
        p("or", p("zerop", v(23)), p("zerop", v(24)))),
      Rule(p("exec", p("append", v(23), v(24)), v(15), v(4)),
        p("exec", v(24), p("exec", v(23), v(15), v(4)), v(4))),
      Rule(p("mc_flatten", v(23), v(24)),
        p("append", p("flatten", v(23)), v(24))),
      Rule(p("member", v(23), p("append", v(0), v(1))),
        p("or", p("member", v(23), v(0)), p("member", v(23), v(1)))),
      Rule(p("member", v(23), p("reverse", v(24))),
        p("member", v(23), v(24))),
      Rule(p("length", p("reverse", v(23))),
        p("length", v(23))),
      Rule(p("member", v(0), p("intersect", v(1), v(2))),
        p("and", p("member", v(0), v(1)), p("member", v(0), v(2)))),
      Rule(p("nth", p("zero"), v(8)),
        p("zero")),
      Rule(p("exp", v(8), p("plus", v(9), v(10))),
        p("times", p("exp", v(8), v(9)), p("exp", v(8), v(10)))),
      Rule(p("exp", v(8), p("times", v(9), v(10))),
        p("exp", p("exp", v(8), v(9)), v(10))),
      Rule(p("reverse_loop", v(23), v(24)),
        p("append", p("reverse", v(23)), v(24))),
      Rule(p("reverse_loop", v(23), p("nil")),
        p("reverse", v(23))),
      Rule(p("count_list", v(25), p("sort_lp", v(23), v(24))),
        p("plus", p("count_list", v(25), v(23)), p("count_list", v(25), v(24)))),
      Rule(p("equal", p("append", v(0), v(1)), p("append", v(0), v(2))),
        p("equal", v(1), v(2))),
      Rule(p("plus", p("remainder", v(23), v(24)), p("times", v(24), p("quotient", v(23), v(24)))),
        p("fix", v(23))),
      Rule(p("power_eval", p("big_plus", v(11), v(8), v(1)), v(1)),
        p("plus", p("power_eval", v(11), v(1)), v(8))),
      Rule(p("power_eval", p("big_plus", v(23), v(24), v(8), v(1)), v(1)),
        p("plus", v(8), p("plus", p("power_eval", v(23), v(1)), p("power_eval", v(24), v(1))))),
      Rule(p("remainder", v(24), p("one")),
        p("zero")),
      Rule(p("lt", p("remainder", v(23), v(24)), v(24)),
        p("not", p("zerop", v(24)))),
      Rule(p("remainder", v(23), v(23)),
        p("zero")),
      Rule(p("lt", p("quotient", v(8), v(9)), v(8)),
        p("and", p("not", p("zerop", v(8))), p("or", p("zerop", v(9)), p("not", p("equal", v(9), p("one")))))),
      Rule(p("lt", p("remainder", v(23), v(24)), v(23)),
        p("and", p("not", p("zerop", v(24))), p("not", p("zerop", v(23))), p("not", p("lt", v(23), v(24))))),
      Rule(p("power_eval", p("power_rep", v(8), v(1)), v(1)),
        p("fix", v(8))),
      Rule(p("power_eval", p("big_plus", p("power_rep", v(8), v(1)), p("power_rep", v(9), v(1)), p("zero"), v(1)), v(1)),
        p("plus", v(8), v(9))),
      Rule(p("gcd", v(23), v(24)),
        p("gcd", v(24), v(23))),
      Rule(p("nth", p("append", v(0), v(1)), v(8)),
        p("append", p("nth", v(0), v(8)), p("nth", v(1), p("difference", v(8), p("length", v(0)))))),
      Rule(p("difference", p("plus", v(23), v(24)), v(23)),
        p("fix", v(24))),
      Rule(p("difference", p("plus", v(24), v(23)), v(23)),
        p("fix", v(24))),
      Rule(p("difference", p("plus", v(23), v(24)), p("plus", v(23), v(25))),
        p("difference", v(24), v(25))),
      Rule(p("times", v(23), p("difference", v(2), v(22))),
        p("difference", p("times", v(2), v(23)), p("times", v(22), v(23)))),
      Rule(p("remainder", p("times", v(23), v(25)), v(25)),
        p("zero")),
      Rule(p("difference", p("plus", v(1), p("plus", v(0), v(2))), v(0)),
        p("plus", v(1), v(2))),
      Rule(p("difference", p("add1", p("plus", v(24), v(25))), v(25)),
        p("add1", v(24))),
      Rule(p("lt", p("plus", v(23), v(24)), p("plus", v(23), v(25))),
        p("lt", v(24), v(25))),
      Rule(p("lt", p("times", v(23), v(25)), p("times", v(24), v(25))),
        p("and", p("not", p("zerop", v(25))), p("lt", v(23), v(24)))),
      Rule(p("lt", v(24), p("plus", v(23), v(24))),
        p("not", p("zerop", v(23)))),
      Rule(p("gcd", p("times", v(23), v(25)), p("times", v(24), v(25))),
        p("times", v(25), p("gcd", v(23), v(24)))),
      Rule(p("value", p("normalize", v(23)), v(0)),
        p("value", v(23), v(0))),
      Rule(p("equal", p("flatten", v(23)), p("cons", v(24), p("nil"))),
        p("and", p("nlistp", v(23)), p("equal", v(23), v(24)))),
      Rule(p("listp", p("gother", v(23))),
        p("listp", v(23))),
      Rule(p("samefringe", v(23), v(24)),
        p("equal", p("flatten", v(23)), p("flatten", v(24)))),
      Rule(p("equal", p("greatest_factor", v(23), v(24)), p("zero")),
        p("and", p("or", p("zerop", v(24)), p("equal", v(24), p("one"))), p("equal", v(23), p("zero")))),
      Rule(p("equal", p("greatest_factor", v(23), v(24)), p("one")),
        p("equal", v(23), p("one"))),
      Rule(p("numberp", p("greatest_factor", v(23), v(24))),
        p("not", p("and", p("or", p("zerop", v(24)), p("equal", v(24), p("one"))), p("not", p("numberp", v(23)))))),
      Rule(p("times_list", p("append", v(23), v(24))),
        p("times", p("times_list", v(23)), p("times_list", v(24)))),
      Rule(p("prime_list", p("append", v(23), v(24))),
        p("and", p("prime_list", v(23)), p("prime_list", v(24)))),
      Rule(p("equal", v(25), p("times", v(22), v(25))),
        p("and", p("numberp", v(25)), p("or", p("equal", v(25), p("zero")), p("equal", v(22), p("one"))))),
      Rule(p("ge", v(23), v(24)),
        p("not", p("lt", v(23), v(24)))),
      Rule(p("equal", v(23), p("times", v(23), v(24))),
        p("or", p("equal", v(23), p("zero")), p("and", p("numberp", v(23)), p("equal", v(24), p("one"))))),
      Rule(p("remainder", p("times", v(24), v(23)), v(24)),
        p("zero")),
      Rule(p("equal", p("times", v(0), v(1)), p("one")),
        p("and", p("not", p("equal", v(0), p("zero"))), p("not", p("equal", v(1), p("zero"))), p("numberp", v(0)), p("numberp", v(1)), p("equal", p("sub1", v(0)), p("zero")), p("equal", p("sub1", v(1)), p("zero")))),
      Rule(p("lt", p("length", p("delete", v(23), v(11))), p("length", v(11))),
        p("member", v(23), v(11))),
      Rule(p("sort2", p("delete", v(23), v(11))),
        p("delete", v(23), p("sort2", v(11)))),
      Rule(p("dsort", v(23)),
        p("sort2", v(23))),
      Rule(p("length", p("cons", v(0), p("cons", v(1), p("cons", v(2), p("cons", v(3), p("cons", v(4), p("cons", v(5), v(6)))))))),
        p("plus", p("six"), p("length", v(6)))),
      Rule(p("difference", p("add1", p("add1", v(23))), p("two")),
        p("fix", v(23))),
      Rule(p("quotient", p("plus", v(23), p("plus", v(23), v(24))), p("two")),
        p("plus", v(23), p("quotient", v(24), p("two")))),
      Rule(p("sigma", p("zero"), v(8)),
        p("quotient", p("times", v(8), p("add1", v(8))), p("two"))),
      Rule(p("plus", v(23), p("add1", v(24))),
        p("if", p("numberp", v(24)), p("add1", p("plus", v(23), v(24))), p("add1", v(23)))),
      Rule(p("equal", p("difference", v(23), v(24)), p("difference", v(25), v(24))),
        p("if", p("lt", v(23), v(24)), p("not", p("lt", v(24), v(25))), p("if", p("lt", v(25), v(24)), p("not", p("lt", v(24), v(23))), p("equal", p("fix", v(23)), p("fix", v(25)))))),
      Rule(p("meaning", p("plus_tree", p("delete", v(23), v(24))), v(0)),
        p("if", p("member", v(23), v(24)), p("difference", p("meaning", p("plus_tree", v(24)), v(0)), p("meaning", v(23), v(0))), p("meaning", p("plus_tree", v(24)), v(0)))),
      Rule(p("times", v(23), p("add1", v(24))),
        p("if", p("numberp", v(24)), p("plus", v(23), p("times", v(23), v(24)), p("fix", v(23))))),
      Rule(p("nth", p("nil"), v(8)),
        p("if", p("zerop", v(8)), p("nil"), p("zero"))),
      Rule(p("last", p("append", v(0), v(1))),
        p("if", p("listp", v(1)), p("last", v(1)), p("if", p("listp", v(0)), p("cons", p("car", p("last", v(0))), v(1)), v(1)))),
      Rule(p("equal", p("lt", v(23), v(24)), v(25)),
        p("if", p("lt", v(23), v(24)), p("equal", p("true"), v(25)), p("equal", p("false"), v(25)))),
      Rule(p("assignment", v(23), p("append", v(0), v(1))),
        p("if", p("assignedp", v(23), v(0)), p("assignment", v(23), v(0)), p("assignment", v(23), v(1)))),
      Rule(p("car", p("gother", v(23))),
        p("if", p("listp", v(23)), p("car", p("flatten", v(23))), p("zero"))),
      Rule(p("flatten", p("cdr", p("gother", v(23)))),
        p("if", p("listp", v(23)), p("cdr", p("flatten", v(23))), p("cons", p("zero"), p("nil")))),
      Rule(p("quotient", p("times", v(24), v(23)), v(24)),
        p("if", p("zerop", v(24)), p("zero"), p("fix", v(23)))),
      Rule(p("get", v(9), p("set", v(8), v(21), v(12))),
        p("if", p("eqp", v(9), v(8)), v(21), p("get", v(9), v(12))))
    )
    entries.reverse.groupBy(_.left.head)
  }
  private val subst: List[Bind] = List(
    Bind(23, p("f", p("plus", p("plus", v(0), v(1)), p("plus", v(2), p("zero"))))),
    Bind(24, p("f", p("times", p("times", v(0), v(1)), p("plus", v(2), v(3))))),
    Bind(25, p("f", p("reverse", p("append", p("append", v(0), v(1)), p("nil"))))),
    Bind(20, p("equal", p("plus", v(0), v(1)), p("difference", v(23), v(24)))),
    Bind(22, p("lt", p("remainder", v(0), v(1)), p("member", v(0), p("length", v(1)))))
  )
  private val theorem = p("implies", p("and", p("implies", v(23), v(24)), p("and", p("implies", v(24), v(25)), p("and", p("implies", v(25), v(20)), p("implies", v(20), v(22))))), p("implies", v(23), v(22)))

  def main(args: Array[String]): Unit = Bench.run { () =>
    var proved = true
    for (_ <- 1 to 40) {
      if (!tautology(rewrite(substitute(subst, theorem)), Nil, Nil)) proved = false
    }
    if (proved) "Proved!\n" else "Cannot prove!\n"
  }
}
