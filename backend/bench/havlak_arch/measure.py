"""Run from the repository root after sourcing env.sh. Writes raw CSVs under WORK."""
import csv
import os
from pathlib import Path
import re
import statistics
import subprocess
import sys

work = Path(sys.argv[1]).resolve()
core = subprocess.check_output(['backend/corecp.sh'], text=True).strip()
peers = Path('backend/_build/awfy/peers.cp').read_text().strip()
jdks = {'graal': Path(os.environ['JAVA_HOME']),
        'hot': Path(os.getenv('HOTSPOT_HOME', str(Path.home()/'.local/opt/jdk-25.0.5.1+2')))}
flags = ['-Xms2g', '-Xmx2g', '--enable-native-access=ALL-UNNAMED',
         '--add-exports=java.base/jdk.internal.vm=ALL-UNNAMED', '--sun-misc-unsafe-memory-access=allow']


def run(vm, variant, count, size=1500):
    cp = [core, work/'jstd-new/classes', work/variant/'classes', work]
    if variant == 'scala':
        cp.insert(1, peers)
    cmd = ['taskset', '-c', '0-5', jdks[vm]/'bin/java', *flags,
           '-cp', ':'.join(map(str, cp)), 'EmitterProbe', 'Havlak', str(count), str(size)]
    result = subprocess.run(cmd, capture_output=True, text=True)
    times = list(map(int, re.findall(r'runtime: (\d+)us', result.stdout)))
    if result.returncode or len(times) != count:
        raise RuntimeError(result.stdout[-500:] + result.stderr[-1500:])
    allocated, gc = map(int, re.search(r'METRICS (\d+) (\d+)', result.stderr).groups())
    return [allocated, gc, *times]


def measure(name, variants, count=100, forks=3):
    with (work/(name+'.csv')).open('w') as output:
        writer = csv.writer(output, lineterminator='\n')
        writer.writerow(['vm', 'version', 'fork', 'allocated_bytes', 'gc_ms',
                         *[f'us{i+1}' for i in range(count)]])
        for j in range(forks):
            for vm in jdks:
                for variant in (variants if j % 2 == 0 else variants[::-1]):
                    row = run(vm, variant, count)
                    writer.writerow([vm, variant, j+1, *row])
                    output.flush()
                    print(vm, variant, j+1, statistics.median(row[2+count//2:])/1000, flush=True)


for version in ['typed', 'v', 'd', 'r', 'vdr', 'vdrb', 'vdrx', 'scala']:
    for size in [1, 15, 150, 1500, 15000]:
        run('graal', version, 1, size)
if '--check-only' not in sys.argv:
    measure('trace', ['stock', 'fork', 'typed'], 60, 1)
    measure('measurements', ['stock', 'typed', 'j', 'v', 'd', 'r', 'vdr'])
    measure('extended', ['vdrb', 'vdr', 'vdrx', 'scala'])
