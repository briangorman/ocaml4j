# OCAMLRUNPARAM l on the interpreter: call-path cost

tests/bench/suite/run.py --iters 12 --only fib,takc,taku,boyer,bdd (GraalVM CE 25, Truffle interpreter).

## Before (call count only)
```
program        ocamlopt  ocamlrun    ocamlj  j/run     j 1st  run proc    j proc j/run proc   (ms; steady = median of last 6)
bdd                86.1    1164.1    1636.5  1.41x    3171.8     13979     22055      1.58x
boyer             139.9     453.9    1630.0  3.59x    3180.1      5471     21680      3.96x
fib                 2.4      11.6       6.7  0.58x     183.7       157       882      5.61x
takc               13.9     139.8     120.8  0.86x     756.9      1697      2447      1.44x
taku               13.9     176.5     201.1  1.14x     737.7      2143      3377      1.58x
geometric mean: ocamlj steady / ocamlrun 1.23x; whole process 2.40x; ocamlj steady / ocamlopt 9.47x
```

## Words counted on every call (rejected)
```
program        ocamlopt  ocamlrun    ocamlj  j/run     j 1st  run proc    j proc j/run proc   (ms; steady = median of last 6)
bdd                88.9    1165.4    1833.5  1.57x    3249.6     13979     23892      1.71x
boyer             142.5     455.7    1666.8  3.66x    3262.8      5510     22477      4.08x
fib                 2.4      11.5       8.9  0.77x     181.1       162       936      5.79x
takc               14.0     138.6     126.6  0.91x     628.1      1690      2420      1.43x
taku               14.0     175.3     206.6  1.18x     745.6      2126      3446      1.62x
geometric mean: ocamlj steady / ocamlrun 1.37x; whole process 2.48x; ocamlj steady / ocamlopt 10.32x
```

## Words counted only for frames of more than 64 slots (committed)
```
program        ocamlopt  ocamlrun    ocamlj  j/run     j 1st  run proc    j proc j/run proc   (ms; steady = median of last 6)
bdd                89.1    1158.0    1597.2  1.38x    3162.5     13912     21199      1.52x
boyer             141.1     459.3    1555.2  3.39x    3217.7      5532     21147      3.82x
fib                 2.4      11.6       6.6  0.56x     185.7       167       906      5.42x
takc               14.0     137.9     118.5  0.86x     713.1      1687      2422      1.44x
taku               14.0     175.1     200.2  1.14x     738.0      2124      3363      1.58x
geometric mean: ocamlj steady / ocamlrun 1.21x; whole process 2.35x; ocamlj steady / ocamlopt 9.16x
```
