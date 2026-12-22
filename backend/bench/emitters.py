"""Compare ocamljc emitters on AWFY. Source and class outputs are isolated per run."""
import argparse
import json
import os
import re
import subprocess
import tempfile
import time
from pathlib import Path
from statistics import median
from awfy import run as suite

HERE = Path(__file__).resolve().parent
BACKEND = HERE.parent


def timed(cmd):
    start = time.perf_counter()
    p = subprocess.run(cmd, text=True, capture_output=True, timeout=600)
    if p.returncode:
        raise RuntimeError(p.stdout[-500:] + p.stderr[-2000:])
    return (time.perf_counter() - start) * 1000, p.stdout, p.stderr


def build(mode, work, std, core):
    dest = work / mode
    classes = dest / 'classes'
    classes.mkdir(parents=True)
    order = (std / 'stdlib.units').read_text().strip().removesuffix(',Std_exit')
    order += ',' + ','.join(u.capitalize() for u in suite.OCAML_UNITS) + ',Std_exit'
    cmd = [BACKEND / '_build/default/ocamljc.exe', '-jvm-emitter', mode, '-nostdlib',
           '-nocwd', '-w', '-a', '-d', dest, '-I', std, '-prims', BACKEND / '_build/prims.tsv',
           *(HERE / 'awfy/ocaml' / (u + '.ml') for u in suite.OCAML_UNITS), '-main', order]
    emit_ms = [timed(cmd)[0] for _ in range(5)]
    java = sorted(dest.glob('*.java'))
    cp = os.pathsep.join([str(classes), str(std / 'classes'), core])
    flags = ['-nowarn', '-cp', cp, '-d', classes, *java]
    cold = timed(['javac', *flags])[0] if java else 0
    if mode == 'direct' and java:
        raise RuntimeError('the direct emitter left Java sources')
    lines = timed(['java', '-cp', work, 'EmitterProbe', 'compile', classes, *(flags if java else [])])[1].splitlines()
    methods = int(lines[-1])
    files = list(classes.glob('*.class'))
    return cp, dict(emit_ms=emit_ms, cold_javac_ms=cold, javac_ms=list(map(float, lines[:-1])),
                    classes=len(files), methods=methods, java_sources=len(java),
                    java_bytes=sum(f.stat().st_size for f in java),
                    class_bytes=sum(f.stat().st_size for f in files))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--iterations', type=int, default=30)
    parser.add_argument('--forks', type=int, default=1)
    parser.add_argument('--only', nargs='+', choices=suite.BENCHMARKS, default=list(suite.BENCHMARKS))
    parser.add_argument('--modes', nargs='+', default=['java', 'direct'], choices=['java', 'direct'])
    parser.add_argument('--c2', action='store_true')
    parser.add_argument('--output', type=Path, default=BACKEND / '_build/emitters.json')
    args = parser.parse_args()
    if args.iterations < 2 or args.forks < 1:
        parser.error('need at least two iterations and one fork')
    std = suite.base.standard_library(None)
    core = suite.base.core_classpath()
    results = dict(jdk=timed(['java', '-version'])[2], builds={}, runs=[])
    args.output.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(dir=BACKEND / '_build') as tmp:
        work = Path(tmp)
        timed(['javac', '-d', work, HERE / 'EmitterProbe.java'])
        paths = {}
        for mode in args.modes:
            paths[mode], stats = build(mode, work, std, core)
            results['builds'][mode] = stats
            print(mode, stats, flush=True)
        for jit in (['default', 'c2'] if args.c2 else ['default']):
            for bench in args.only:
                for fork in range(args.forks):
                    for mode in (reversed(paths) if fork % 2 else paths):
                        flags = ['-XX:-UseJVMCICompiler'] if jit == 'c2' else []
                        wall, out, err = timed(['java', *flags, *suite.JVM_FLAGS, '-cp',
                            str(work) + os.pathsep + paths[mode], 'EmitterProbe', bench,
                            str(args.iterations), str(suite.BENCHMARKS[bench])])
                        times = list(map(int, re.findall(r'iterations=1 runtime: (\d+)us', out)))
                        metrics = re.search(r'METRICS (\d+) (\d+)', err)
                        if len(times) != args.iterations or not metrics:
                            raise RuntimeError(out[-300:] + err)
                        allocated, gc = map(int, metrics.groups())
                        steady = median(times[len(times)//2:]) / 1000
                        results['runs'].append(dict(jit=jit, bench=bench, fork=fork, mode=mode,
                            us=times, steady_ms=steady, wall_ms=wall, allocated_bytes=allocated, gc_ms=gc))
                        args.output.write_text(json.dumps(results, indent=2) + '\n')
                        print(jit, bench, fork, mode, steady, flush=True)


if __name__ == '__main__':
    main()
