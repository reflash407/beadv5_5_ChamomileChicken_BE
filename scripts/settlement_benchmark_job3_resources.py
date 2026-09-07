"""JVM and container counters used to assess Job 3 worker configurations."""

import re


GC_HEAP = re.compile(r"GC\(\d+\) Pause (.*?) (\d+)M->(\d+)M\((\d+)M\) [\d.]+ms$")
JVM_OOM = re.compile(r"(?:java\.lang\.)?OutOfMemoryError(?::|\b)")

CGROUP_COMMAND = """
cd /sys/fs/cgroup
for metric in memory.peak memory.events cpu.stat; do
    if [ -r "$metric" ]; then
        printf '[%s]\n' "$metric"
        cat "$metric"
    fi
done
"""


def read_cgroup(benchmark, container):
    output = benchmark.run(["docker", "exec", container, "sh", "-c", CGROUP_COMMAND], timeout=5)
    data = {}
    section = ""
    for line in output.splitlines():
        if line.startswith("[") and line.endswith("]"):
            section = line[1:-1]
        elif section == "memory.peak":
            if line.isdigit():
                data["memory_peak_bytes"] = int(line)
        else:
            key, value = line.split()
            data[f"{section}.{key}"] = int(value)
    return data


def cgroup_metrics(samples):
    def last_value(key):
        return next((sample[key] for sample in reversed(samples) if key in sample), None)

    memory_peak = last_value("memory_peak_bytes")
    throttled_us = last_value("cpu.stat.throttled_usec")
    cpu_periods = last_value("cpu.stat.nr_periods")
    throttled_periods = last_value("cpu.stat.nr_throttled")
    return {
        "batch_cgroup_samples": len(samples),
        "batch_cgroup_memory_peak_mib": round(memory_peak / 1024**2, 2) if memory_peak is not None else None,
        "batch_cgroup_memory_limit_events": last_value("memory.events.max"),
        "batch_cgroup_oom_events": last_value("memory.events.oom"),
        "batch_cgroup_oom_kills": last_value("memory.events.oom_kill"),
        "batch_cpu_periods_sampled": cpu_periods,
        "batch_cpu_throttled_periods_sampled": throttled_periods,
        "batch_cpu_throttled_period_pct": round(100 * throttled_periods / cpu_periods, 2)
        if cpu_periods and throttled_periods is not None else None,
        "batch_cpu_throttled_ms_sampled": round(throttled_us / 1000, 2) if throttled_us is not None else None,
    }


def jvm_memory_metrics(log):
    events = [match.groups() for line in log.splitlines() if (match := GC_HEAP.search(line))]
    return {
        "jvm_heap_used_before_gc_max_mib": max((int(event[1]) for event in events), default=None),
        "jvm_heap_used_after_gc_max_mib": max((int(event[2]) for event in events), default=None),
        "jvm_heap_capacity_max_mib": max((int(event[3]) for event in events), default=None),
        "jvm_full_gc_count": sum(event[0].startswith("Full") for event in events) if events else None,
        "jvm_oom": bool(JVM_OOM.search(log)),
    }
