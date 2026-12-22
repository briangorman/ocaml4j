// Port of tests/bench/suite/programs/boyer.ml from the OCaml 5.2.1 testsuite
// (LGPL-2.1 with the OCaml linking exception).
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

public class boyer {
    sealed interface Term permits Var, Prop {}
    record Var(int index) implements Term {}
    record Prop(String head, List<Term> args) implements Term {}
    record Rule(Prop left, Term right) {}
    record Bind(int index, Term value, Bind next) {}
    record Assumption(Term term, Assumption next) {}

    static Var v(int index) {
        return new Var(index);
    }

    static Prop p(String head, Term... args) {
        return new Prop(head, List.of(args));
    }

    static final Map<String, List<Rule>> RULES = new HashMap<>();
    static final Bind UNIFY_FAILURE = new Bind(-1, null, null);

    static void add(Prop left, Term right) {
        RULES.computeIfAbsent(left.head(), ignored -> new ArrayList<>()).add(0, new Rule(left, right));
    }

    static Term binding(int index, Bind subst) {
        for (Bind entry = subst; entry != null; entry = entry.next()) {
            if (entry.index() == index) return entry.value();
        }
        return null;
    }

    static Term substitute(Bind subst, Term term, Term root) {
        if (term instanceof Var variable) {
            Term value = binding(variable.index(), subst);
            return value == null ? root : value;
        }
        Prop prop = (Prop) term;
        List<Term> args = new ArrayList<>(prop.args().size());
        for (Term arg : prop.args()) args.add(substitute(subst, arg, root));
        return new Prop(prop.head(), args);
    }

    static Bind unify(Term term, Term pattern, Bind subst) {
        if (pattern instanceof Var variable) {
            Term value = binding(variable.index(), subst);
            if (value == null) return new Bind(variable.index(), term, subst);
            return value.equals(term) ? subst : UNIFY_FAILURE;
        }
        Prop left = (Prop) pattern;
        if (!(term instanceof Prop candidate)
                || candidate.head() != left.head() || candidate.args().size() != left.args().size()) {
            return UNIFY_FAILURE;
        }
        for (int i = 0; i < left.args().size(); i++) {
            subst = unify(candidate.args().get(i), left.args().get(i), subst);
            if (subst == UNIFY_FAILURE) return UNIFY_FAILURE;
        }
        return subst;
    }

    static Term rewrite(Term term) {
        if (!(term instanceof Prop prop)) return term;
        List<Term> args = new ArrayList<>(prop.args().size());
        for (Term arg : prop.args()) args.add(rewrite(arg));
        Prop rewritten = new Prop(prop.head(), args);
        for (Rule rule : RULES.getOrDefault(prop.head(), List.of())) {
            Bind subst = unify(rewritten, rule.left(), null);
            if (subst != UNIFY_FAILURE) return rewrite(substitute(subst, rule.right(), rule.right()));
        }
        return rewritten;
    }

    static boolean known(Term term, String constant, Assumption assumptions) {
        if (term instanceof Prop prop && prop.head() == constant) return true;
        for (Assumption entry = assumptions; entry != null; entry = entry.next()) {
            if (term.equals(entry.term())) return true;
        }
        return false;
    }

    static boolean tautology(Term term, Assumption truths, Assumption falsehoods) {
        if (known(term, "true", truths)) return true;
        if (known(term, "false", falsehoods)) return false;
        if (!(term instanceof Prop prop) || prop.head() != "if" || prop.args().size() != 3) return false;
        Term test = prop.args().get(0);
        Term yes = prop.args().get(1);
        Term no = prop.args().get(2);
        if (known(test, "true", truths)) return tautology(yes, truths, falsehoods);
        if (known(test, "false", falsehoods)) return tautology(no, truths, falsehoods);
        return tautology(yes, new Assumption(test, truths), falsehoods)
            && tautology(no, truths, new Assumption(test, falsehoods));
    }

    // The original lemma set, in insertion order.
    static {
        add(p("compile", v(5)),
            p("reverse", p("codegen", p("optimize", v(5)), p("nil"))));
        add(p("eqp", v(23), v(24)),
            p("equal", p("fix", v(23)), p("fix", v(24))));
        add(p("gt", v(23), v(24)),
            p("lt", v(24), v(23)));
        add(p("le", v(23), v(24)),
            p("ge", v(24), v(23)));
        add(p("ge", v(23), v(24)),
            p("le", v(24), v(23)));
        add(p("boolean", v(23)),
            p("or", p("equal", v(23), p("true")), p("equal", v(23), p("false"))));
        add(p("iff", v(23), v(24)),
            p("and", p("implies", v(23), v(24)), p("implies", v(24), v(23))));
        add(p("even1", v(23)),
            p("if", p("zerop", v(23)), p("true"), p("odd", p("sub1", v(23)))));
        add(p("countps_", v(11), v(15)),
            p("countps_loop", v(11), v(15), p("zero")));
        add(p("fact_", v(8)),
            p("fact_loop", v(8), p("one")));
        add(p("reverse_", v(23)),
            p("reverse_loop", v(23), p("nil")));
        add(p("divides", v(23), v(24)),
            p("zerop", p("remainder", v(24), v(23))));
        add(p("assume_true", v(21), v(0)),
            p("cons", p("cons", v(21), p("true")), v(0)));
        add(p("assume_false", v(21), v(0)),
            p("cons", p("cons", v(21), p("false")), v(0)));
        add(p("tautology_checker", v(23)),
            p("tautologyp", p("normalize", v(23)), p("nil")));
        add(p("falsify", v(23)),
            p("falsify1", p("normalize", v(23)), p("nil")));
        add(p("prime", v(23)),
            p("and", p("not", p("zerop", v(23))), p("not", p("equal", v(23), p("add1", p("zero")))), p("prime1", v(23), p("sub1", v(23)))));
        add(p("and", v(15), v(16)),
            p("if", v(15), p("if", v(16), p("true"), p("false")), p("false")));
        add(p("or", v(15), v(16)),
            p("if", v(15), p("true"), p("if", v(16), p("true"), p("false")), p("false")));
        add(p("not", v(15)),
            p("if", v(15), p("false"), p("true")));
        add(p("implies", v(15), v(16)),
            p("if", v(15), p("if", v(16), p("true"), p("false")), p("true")));
        add(p("fix", v(23)),
            p("if", p("numberp", v(23)), v(23), p("zero")));
        add(p("if", p("if", v(0), v(1), v(2)), v(3), v(4)),
            p("if", v(0), p("if", v(1), v(3), v(4)), p("if", v(2), v(3), v(4))));
        add(p("zerop", v(23)),
            p("or", p("equal", v(23), p("zero")), p("not", p("numberp", v(23)))));
        add(p("plus", p("plus", v(23), v(24)), v(25)),
            p("plus", v(23), p("plus", v(24), v(25))));
        add(p("equal", p("plus", v(0), v(1)), p("zero")),
            p("and", p("zerop", v(0)), p("zerop", v(1))));
        add(p("difference", v(23), v(23)),
            p("zero"));
        add(p("equal", p("plus", v(0), v(1)), p("plus", v(0), v(2))),
            p("equal", p("fix", v(1)), p("fix", v(2))));
        add(p("equal", p("zero"), p("difference", v(23), v(24))),
            p("not", p("gt", v(24), v(23))));
        add(p("equal", v(23), p("difference", v(23), v(24))),
            p("and", p("numberp", v(23)), p("or", p("equal", v(23), p("zero")), p("zerop", v(24)))));
        add(p("meaning", p("plus_tree", p("append", v(23), v(24))), v(0)),
            p("plus", p("meaning", p("plus_tree", v(23)), v(0)), p("meaning", p("plus_tree", v(24)), v(0))));
        add(p("meaning", p("plus_tree", p("plus_fringe", v(23))), v(0)),
            p("fix", p("meaning", v(23), v(0))));
        add(p("append", p("append", v(23), v(24)), v(25)),
            p("append", v(23), p("append", v(24), v(25))));
        add(p("reverse", p("append", v(0), v(1))),
            p("append", p("reverse", v(1)), p("reverse", v(0))));
        add(p("times", v(23), p("plus", v(24), v(25))),
            p("plus", p("times", v(23), v(24)), p("times", v(23), v(25))));
        add(p("times", p("times", v(23), v(24)), v(25)),
            p("times", v(23), p("times", v(24), v(25))));
        add(p("equal", p("times", v(23), v(24)), p("zero")),
            p("or", p("zerop", v(23)), p("zerop", v(24))));
        add(p("exec", p("append", v(23), v(24)), v(15), v(4)),
            p("exec", v(24), p("exec", v(23), v(15), v(4)), v(4)));
        add(p("mc_flatten", v(23), v(24)),
            p("append", p("flatten", v(23)), v(24)));
        add(p("member", v(23), p("append", v(0), v(1))),
            p("or", p("member", v(23), v(0)), p("member", v(23), v(1))));
        add(p("member", v(23), p("reverse", v(24))),
            p("member", v(23), v(24)));
        add(p("length", p("reverse", v(23))),
            p("length", v(23)));
        add(p("member", v(0), p("intersect", v(1), v(2))),
            p("and", p("member", v(0), v(1)), p("member", v(0), v(2))));
        add(p("nth", p("zero"), v(8)),
            p("zero"));
        add(p("exp", v(8), p("plus", v(9), v(10))),
            p("times", p("exp", v(8), v(9)), p("exp", v(8), v(10))));
        add(p("exp", v(8), p("times", v(9), v(10))),
            p("exp", p("exp", v(8), v(9)), v(10)));
        add(p("reverse_loop", v(23), v(24)),
            p("append", p("reverse", v(23)), v(24)));
        add(p("reverse_loop", v(23), p("nil")),
            p("reverse", v(23)));
        add(p("count_list", v(25), p("sort_lp", v(23), v(24))),
            p("plus", p("count_list", v(25), v(23)), p("count_list", v(25), v(24))));
        add(p("equal", p("append", v(0), v(1)), p("append", v(0), v(2))),
            p("equal", v(1), v(2)));
        add(p("plus", p("remainder", v(23), v(24)), p("times", v(24), p("quotient", v(23), v(24)))),
            p("fix", v(23)));
        add(p("power_eval", p("big_plus", v(11), v(8), v(1)), v(1)),
            p("plus", p("power_eval", v(11), v(1)), v(8)));
        add(p("power_eval", p("big_plus", v(23), v(24), v(8), v(1)), v(1)),
            p("plus", v(8), p("plus", p("power_eval", v(23), v(1)), p("power_eval", v(24), v(1)))));
        add(p("remainder", v(24), p("one")),
            p("zero"));
        add(p("lt", p("remainder", v(23), v(24)), v(24)),
            p("not", p("zerop", v(24))));
        add(p("remainder", v(23), v(23)),
            p("zero"));
        add(p("lt", p("quotient", v(8), v(9)), v(8)),
            p("and", p("not", p("zerop", v(8))), p("or", p("zerop", v(9)), p("not", p("equal", v(9), p("one"))))));
        add(p("lt", p("remainder", v(23), v(24)), v(23)),
            p("and", p("not", p("zerop", v(24))), p("not", p("zerop", v(23))), p("not", p("lt", v(23), v(24)))));
        add(p("power_eval", p("power_rep", v(8), v(1)), v(1)),
            p("fix", v(8)));
        add(p("power_eval", p("big_plus", p("power_rep", v(8), v(1)), p("power_rep", v(9), v(1)), p("zero"), v(1)), v(1)),
            p("plus", v(8), v(9)));
        add(p("gcd", v(23), v(24)),
            p("gcd", v(24), v(23)));
        add(p("nth", p("append", v(0), v(1)), v(8)),
            p("append", p("nth", v(0), v(8)), p("nth", v(1), p("difference", v(8), p("length", v(0))))));
        add(p("difference", p("plus", v(23), v(24)), v(23)),
            p("fix", v(24)));
        add(p("difference", p("plus", v(24), v(23)), v(23)),
            p("fix", v(24)));
        add(p("difference", p("plus", v(23), v(24)), p("plus", v(23), v(25))),
            p("difference", v(24), v(25)));
        add(p("times", v(23), p("difference", v(2), v(22))),
            p("difference", p("times", v(2), v(23)), p("times", v(22), v(23))));
        add(p("remainder", p("times", v(23), v(25)), v(25)),
            p("zero"));
        add(p("difference", p("plus", v(1), p("plus", v(0), v(2))), v(0)),
            p("plus", v(1), v(2)));
        add(p("difference", p("add1", p("plus", v(24), v(25))), v(25)),
            p("add1", v(24)));
        add(p("lt", p("plus", v(23), v(24)), p("plus", v(23), v(25))),
            p("lt", v(24), v(25)));
        add(p("lt", p("times", v(23), v(25)), p("times", v(24), v(25))),
            p("and", p("not", p("zerop", v(25))), p("lt", v(23), v(24))));
        add(p("lt", v(24), p("plus", v(23), v(24))),
            p("not", p("zerop", v(23))));
        add(p("gcd", p("times", v(23), v(25)), p("times", v(24), v(25))),
            p("times", v(25), p("gcd", v(23), v(24))));
        add(p("value", p("normalize", v(23)), v(0)),
            p("value", v(23), v(0)));
        add(p("equal", p("flatten", v(23)), p("cons", v(24), p("nil"))),
            p("and", p("nlistp", v(23)), p("equal", v(23), v(24))));
        add(p("listp", p("gother", v(23))),
            p("listp", v(23)));
        add(p("samefringe", v(23), v(24)),
            p("equal", p("flatten", v(23)), p("flatten", v(24))));
        add(p("equal", p("greatest_factor", v(23), v(24)), p("zero")),
            p("and", p("or", p("zerop", v(24)), p("equal", v(24), p("one"))), p("equal", v(23), p("zero"))));
        add(p("equal", p("greatest_factor", v(23), v(24)), p("one")),
            p("equal", v(23), p("one")));
        add(p("numberp", p("greatest_factor", v(23), v(24))),
            p("not", p("and", p("or", p("zerop", v(24)), p("equal", v(24), p("one"))), p("not", p("numberp", v(23))))));
        add(p("times_list", p("append", v(23), v(24))),
            p("times", p("times_list", v(23)), p("times_list", v(24))));
        add(p("prime_list", p("append", v(23), v(24))),
            p("and", p("prime_list", v(23)), p("prime_list", v(24))));
        add(p("equal", v(25), p("times", v(22), v(25))),
            p("and", p("numberp", v(25)), p("or", p("equal", v(25), p("zero")), p("equal", v(22), p("one")))));
        add(p("ge", v(23), v(24)),
            p("not", p("lt", v(23), v(24))));
        add(p("equal", v(23), p("times", v(23), v(24))),
            p("or", p("equal", v(23), p("zero")), p("and", p("numberp", v(23)), p("equal", v(24), p("one")))));
        add(p("remainder", p("times", v(24), v(23)), v(24)),
            p("zero"));
        add(p("equal", p("times", v(0), v(1)), p("one")),
            p("and", p("not", p("equal", v(0), p("zero"))), p("not", p("equal", v(1), p("zero"))), p("numberp", v(0)), p("numberp", v(1)), p("equal", p("sub1", v(0)), p("zero")), p("equal", p("sub1", v(1)), p("zero"))));
        add(p("lt", p("length", p("delete", v(23), v(11))), p("length", v(11))),
            p("member", v(23), v(11)));
        add(p("sort2", p("delete", v(23), v(11))),
            p("delete", v(23), p("sort2", v(11))));
        add(p("dsort", v(23)),
            p("sort2", v(23)));
        add(p("length", p("cons", v(0), p("cons", v(1), p("cons", v(2), p("cons", v(3), p("cons", v(4), p("cons", v(5), v(6)))))))),
            p("plus", p("six"), p("length", v(6))));
        add(p("difference", p("add1", p("add1", v(23))), p("two")),
            p("fix", v(23)));
        add(p("quotient", p("plus", v(23), p("plus", v(23), v(24))), p("two")),
            p("plus", v(23), p("quotient", v(24), p("two"))));
        add(p("sigma", p("zero"), v(8)),
            p("quotient", p("times", v(8), p("add1", v(8))), p("two")));
        add(p("plus", v(23), p("add1", v(24))),
            p("if", p("numberp", v(24)), p("add1", p("plus", v(23), v(24))), p("add1", v(23))));
        add(p("equal", p("difference", v(23), v(24)), p("difference", v(25), v(24))),
            p("if", p("lt", v(23), v(24)), p("not", p("lt", v(24), v(25))), p("if", p("lt", v(25), v(24)), p("not", p("lt", v(24), v(23))), p("equal", p("fix", v(23)), p("fix", v(25))))));
        add(p("meaning", p("plus_tree", p("delete", v(23), v(24))), v(0)),
            p("if", p("member", v(23), v(24)), p("difference", p("meaning", p("plus_tree", v(24)), v(0)), p("meaning", v(23), v(0))), p("meaning", p("plus_tree", v(24)), v(0))));
        add(p("times", v(23), p("add1", v(24))),
            p("if", p("numberp", v(24)), p("plus", v(23), p("times", v(23), v(24)), p("fix", v(23)))));
        add(p("nth", p("nil"), v(8)),
            p("if", p("zerop", v(8)), p("nil"), p("zero")));
        add(p("last", p("append", v(0), v(1))),
            p("if", p("listp", v(1)), p("last", v(1)), p("if", p("listp", v(0)), p("cons", p("car", p("last", v(0))), v(1)), v(1))));
        add(p("equal", p("lt", v(23), v(24)), v(25)),
            p("if", p("lt", v(23), v(24)), p("equal", p("true"), v(25)), p("equal", p("false"), v(25))));
        add(p("assignment", v(23), p("append", v(0), v(1))),
            p("if", p("assignedp", v(23), v(0)), p("assignment", v(23), v(0)), p("assignment", v(23), v(1))));
        add(p("car", p("gother", v(23))),
            p("if", p("listp", v(23)), p("car", p("flatten", v(23))), p("zero")));
        add(p("flatten", p("cdr", p("gother", v(23)))),
            p("if", p("listp", v(23)), p("cdr", p("flatten", v(23))), p("cons", p("zero"), p("nil"))));
        add(p("quotient", p("times", v(24), v(23)), v(24)),
            p("if", p("zerop", v(24)), p("zero"), p("fix", v(23))));
        add(p("get", v(9), p("set", v(8), v(21), v(12))),
            p("if", p("eqp", v(9), v(8)), v(21), p("get", v(9), v(12))));
    }
    static final Bind SUBST =
        new Bind(23, p("f", p("plus", p("plus", v(0), v(1)), p("plus", v(2), p("zero")))),
        new Bind(24, p("f", p("times", p("times", v(0), v(1)), p("plus", v(2), v(3)))),
        new Bind(25, p("f", p("reverse", p("append", p("append", v(0), v(1)), p("nil")))),
        new Bind(20, p("equal", p("plus", v(0), v(1)), p("difference", v(23), v(24))),
        new Bind(22, p("lt", p("remainder", v(0), v(1)), p("member", v(0), p("length", v(1)))),
        null)))));
    static final Term THEOREM = p("implies", p("and", p("implies", v(23), v(24)), p("and", p("implies", v(24), v(25)), p("and", p("implies", v(25), v(20)), p("implies", v(20), v(22))))), p("implies", v(23), v(22)));

    static String work() {
        boolean proved = true;
        for (int i = 0; i < 40; i++) {
            if (!tautology(rewrite(substitute(SUBST, THEOREM, THEOREM)), null, null)) proved = false;
        }
        return proved ? "Proved!\n" : "Cannot prove!\n";
    }

    public static void main(String[] args) {
        int iters = Integer.parseInt(System.getenv().getOrDefault("BENCH_ITERS", "10"));
        String result = "";
        for (int i = 1; i <= iters; i++) {
            long start = System.nanoTime();
            result = work();
            System.err.printf("iter %d %.3f%n", i, (System.nanoTime() - start) / 1e6);
        }
        System.out.print(result);
    }
}
