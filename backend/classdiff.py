#!/usr/bin/env python3
"""Compares the class files ocamljc writes (backend/jvm_java.ml) with javac's for the same
generated Java: classes, members, instructions, exception tables and the lines of calls.

    backend/classdiff.py DIRECT-CLASSES JAVAC-CLASSES [--show N]

Constant pool order, frames' encoding and javac's cosmetic attributes are ignored. Prints the
methods whose instructions differ; exits 1 if a class or member is missing, or if a call has
another line (backtraces depend on them)."""
import argparse
from collections import Counter
from pathlib import Path
import struct
import sys

LENGTHS = {16: 1, 17: 2, 18: 1, 19: 2, 20: 2, 132: 2, 185: 4, 186: 4, 188: 1, 192: 2, 193: 2, 187: 2, 189: 2,
           197: 3, 200: 4, 201: 4, 169: 1}
LENGTHS.update({op: 1 for op in [*range(21, 26), *range(54, 59)]})
LENGTHS.update({op: 2 for op in [*range(153, 169), *range(178, 185), 198, 199]})
INVOKES = range(182, 187)


class ClassFile:
    def __init__(self, data):
        self.data, self.at = data, 8
        self.pool = [None]
        count = self.u2()
        while len(self.pool) < count:
            tag = self.u1()
            if tag == 1:
                n = self.u2()
                self.pool.append((1, data[self.at:self.at + n]))
                self.at += n
            elif tag in (5, 6):
                self.pool += [(tag, data[self.at:self.at + 8]), None]
                self.at += 8
            elif tag in (7, 8, 16, 19, 20):
                self.pool.append((tag, self.u2()))
            elif tag == 15:
                self.pool.append((tag, self.u1(), self.u2()))
            elif tag in (3, 4):
                self.pool.append((tag, self.u4()))
            else:
                self.pool.append((tag, self.u2(), self.u2()))
        self.flags, self.name, self.super = self.u2(), self.constant(self.u2()), self.constant(self.u2())
        self.interfaces = [self.constant(self.u2()) for _ in range(self.u2())]
        self.fields = {k: f for k, f, _ in self.members()}
        methods = self.members()
        self.attributes = self.read_attributes()
        self.bootstraps = []
        if b"BootstrapMethods" in self.attributes:
            self.at = self.attributes[b"BootstrapMethods"][0]
            for _ in range(self.u2()):
                self.bootstraps.append((self.constant(self.u2()), *[self.constant(self.u2()) for _ in range(self.u2())]))
        self.methods = {k: (f, self.code(a[b"Code"][0]) if b"Code" in a else None) for k, f, a in methods}

    def u1(self):
        self.at += 1
        return self.data[self.at - 1]

    def u2(self):
        self.at += 2
        return struct.unpack_from(">H", self.data, self.at - 2)[0]

    def u4(self):
        self.at += 4
        return struct.unpack_from(">i", self.data, self.at - 4)[0]

    def constant(self, i):
        c = self.pool[i]
        if c[0] in (1, 3, 4, 5, 6):
            return c[1]
        if c[0] == 18:
            return (*self.bootstraps[c[1]], self.constant(c[2]))
        if c[0] == 15:
            return (c[1], self.constant(c[2]))
        return tuple(self.constant(j) for j in c[1:]) if len(c) > 2 else self.constant(c[1])

    def read_attributes(self):
        out = {}
        for _ in range(self.u2()):
            name, n = self.constant(self.u2()), self.u4()
            out[name] = (self.at, n)
            self.at += n
        return out

    def members(self):
        out = []
        for _ in range(self.u2()):
            flags, name, desc = self.u2(), self.constant(self.u2()), self.constant(self.u2())
            out.append(((name.decode(), desc.decode()), flags, self.read_attributes()))
        return out

    def code(self, start):
        """The instructions (opcode, operand, with targets as instruction numbers), the exception
        table and the line of each call."""
        self.at = start + 4
        n = self.u4()
        base, d = self.at, self.data
        pc, at, instrs = 0, {}, []
        while pc < n:
            at[pc] = len(instrs)
            op, p = d[base + pc], base + pc + 1
            size = 1 + LENGTHS.get(op, 0)
            operand = None
            if op in (170, 171):
                p = base + (pc + 4 & ~3)
                default, a = struct.unpack_from(">ii", d, p)
                if op == 170:
                    b = struct.unpack_from(">i", d, p + 8)[0]
                    offsets = struct.unpack_from(f">{b - a + 1}i", d, p + 12)
                    operand = [("to", pc + default), a, b] + [("to", pc + o) for o in offsets]
                    size = p + 12 + 4 * len(offsets) - base - pc
                else:
                    pairs = struct.unpack_from(f">{2 * a}i", d, p + 8)
                    operand = [("to", pc + default)] + [x for i in range(a) for x in (pairs[2 * i], ("to", pc + pairs[2 * i + 1]))]
                    size = p + 8 + 8 * a - base - pc
            elif op == 196:
                size = 6 if d[p] == 132 else 4
                operand = d[p:p + size - 1]
            elif 153 <= op <= 168 or op in (198, 199):
                operand = [("to", pc + struct.unpack_from(">h", d, p)[0])]
            elif op in (200, 201):
                operand = [("to", pc + struct.unpack_from(">i", d, p)[0])]
            elif op == 18:
                op, operand = 19, self.constant(d[p])
            elif op in (19, 20, *range(178, 188), 189, 192, 193):
                operand = self.constant(struct.unpack_from(">H", d, p)[0])
            elif size > 1:
                operand = d[p:p + size - 1]
            instrs.append((op, operand, pc))
            pc += size
        at[n] = len(instrs)
        self.at = base + n
        table = []
        for _ in range(self.u2()):
            a, b, h, c = self.u2(), self.u2(), self.u2(), self.u2()
            table.append((at[a], at[b], at[h], self.constant(c) if c else None))
        attributes = self.read_attributes()
        rows = []
        if b"LineNumberTable" in attributes:
            self.at = attributes[b"LineNumberTable"][0]
            rows = [(self.u2(), self.u2()) for _ in range(self.u2())]
        rows.sort(key=lambda r: r[0])
        calls, line, k = [], 0, 0
        for op, operand, pc in instrs:
            while k < len(rows) and rows[k][0] <= pc:
                line = rows[k][1]
                k += 1
            if op in INVOKES:
                calls.append((operand, line))
        resolve = lambda o: [("to", at[x[1]]) if isinstance(x, tuple) else x for x in o] if isinstance(o, list) else o
        return [(op, resolve(o)) for op, o, _ in instrs], table, calls, n


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("direct", type=Path)
    parser.add_argument("javac", type=Path)
    parser.add_argument("--show", type=int, default=10, help="methods to show")
    args = parser.parse_args()
    ours = {p.name for p in args.direct.glob("*.class")}
    theirs = {p.name for p in args.javac.glob("*.class")}
    errors, shown, counts = [], 0, Counter()
    for name in sorted(ours ^ theirs):
        errors.append(f"only in {'direct' if name in ours else 'javac'}: {name}")
    for name in sorted(ours & theirs):
        a, b = ClassFile((args.direct / name).read_bytes()), ClassFile((args.javac / name).read_bytes())
        counts["classes"] += 1
        if (a.flags, a.super, a.interfaces) != (b.flags, b.super, b.interfaces):
            errors.append(f"{name}: class flags, superclass or interfaces differ: {a.flags:#x} {b.flags:#x}")
        for attribute in (b"NestHost", b"NestMembers"):
            if (attribute in a.attributes) != (attribute in b.attributes):
                errors.append(f"{name}: {attribute.decode()} differs")
        for kind, x, y in (("field", a.fields, b.fields), ("method", {k: v[0] for k, v in a.methods.items()},
                                                           {k: v[0] for k, v in b.methods.items()})):
            if x != y:
                diff = sorted(set(x.items()) ^ set(y.items()))
                errors.append(f"{name}: {kind}s differ: {diff[:4]}")
        for key in a.methods.keys() & b.methods.keys():
            x, y = a.methods[key][1], b.methods[key][1]
            if x is None or y is None:
                continue
            counts["methods"] += 1
            counts["direct bytes"] += x[3]
            counts["javac bytes"] += y[3]
            lines = [(c, d) for c, d in zip(x[2], y[2]) if c != d] if len(x[2]) == len(y[2]) else [("count", len(x[2]), len(y[2]))]
            if lines:
                counts["call lines differ"] += 1
                errors.append(f"{name} {key[0]}: calls or their lines differ: {lines[:2]}")
            if x[:2] == y[:2]:
                counts["identical methods"] += 1
            else:
                counts["larger" if x[3] > y[3] else "smaller" if x[3] < y[3] else "same size, differing"] += 1
                if shown < args.show:
                    shown += 1
                    i = next((i for i, (p, q) in enumerate(zip(x[0], y[0])) if p != q), min(len(x[0]), len(y[0])))
                    print(f"{name} {key[0]}: {x[3]} and {y[3]} bytes, from instruction {i}")
                    print("   direct", x[0][max(0, i - 2):i + 6])
                    print("   javac ", y[0][max(0, i - 2):i + 6])
    for e in errors[:args.show]:
        print("error:", e)
    print(", ".join(f"{k} {v}" for k, v in counts.items()), f"errors {len(errors)}")
    return bool(errors) or not counts["classes"]


if __name__ == "__main__":
    sys.exit(main())
