"""Measure one fresh benchmark process, excluding the resource-cap wrapper."""
import subprocess
import sys
import time


if __name__ == "__main__":
    # Let the system time process collect the application's RSS. Measuring a
    # direct Python child can give small applications the parent's RSS floor.
    time_command = ["/usr/bin/time", "-l"] if sys.platform == "darwin" else [
        "/usr/bin/time", "-f", "peer-rss %M",
    ]
    start = time.perf_counter()
    result = subprocess.run([*time_command, *sys.argv[1:]], stderr=subprocess.PIPE, text=True)
    elapsed_ms = (time.perf_counter() - start) * 1000
    sys.stderr.write(result.stderr)
    for line in reversed(result.stderr.splitlines()):
        if sys.platform == "darwin" and line.endswith("maximum resident set size"):
            rss_mib = int(line.split()[0]) / 1024**2
            break
        if line.startswith("peer-rss "):
            rss_mib = int(line.split()[1]) / 1024
            break
    else:
        sys.exit(result.returncode or "cold measurement could not read peak RSS")
    print(f"peer-cold {elapsed_ms:.6f} {rss_mib:.6f}", file=sys.stderr)
    sys.exit(result.returncode)
