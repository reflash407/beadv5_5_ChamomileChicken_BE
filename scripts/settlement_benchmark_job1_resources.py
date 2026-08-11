"""Sample CPU and memory for the Job 1 batch and its PostgreSQL container."""

from contextlib import contextmanager
import json
import re
from statistics import mean
import subprocess
from threading import Event, Thread
import time


MEMORY_UNIT = {"B": 1, "KiB": 1024, "MiB": 1024**2, "GiB": 1024**3,
               "kB": 1000, "MB": 1000**2, "GB": 1000**3}


def memory_mib(value):
    match = re.fullmatch(r"([\d.]+)\s*(KiB|MiB|GiB|kB|MB|GB|B)", value.strip())
    return round(float(match[1]) * MEMORY_UNIT[match[2]] / 1024**2, 3) if match else None


@contextmanager
def monitor_resources(benchmark, output, containers):
    stop = Event()
    samples, errors = [], []
    roles = {container: role for role, container in containers.items()}
    started = time.monotonic()

    def sample():
        command = ["docker", "stats", "--no-stream", "--format", "{{json .}}", *roles]
        while not stop.is_set():
            try:
                output_lines = benchmark.run(command, timeout=8).splitlines()
                if stop.is_set():
                    return
                for line in output_lines:
                    values = json.loads(line)
                    memory = memory_mib(values["MemUsage"].split("/")[0])
                    if memory == 0:
                        continue  # Docker can report zero once the container stops.
                    samples.append({"seconds": round(time.monotonic() - started, 3), "role": roles[values["Name"]],
                                    "cpu_pct_one_core": float(values["CPUPerc"].rstrip("%")),
                                    "memory_mib": memory})
            except (OSError, ValueError, KeyError, RuntimeError, subprocess.SubprocessError) as error:
                if not stop.is_set():
                    errors.append(str(error))
            stop.wait(2)

    observer = Thread(target=sample, name="job1-docker-stats", daemon=True)
    observer.start()
    try:
        yield
    finally:
        stop.set()
        observer.join()
        output.write_text(json.dumps({"samples": samples, "errors": errors}, indent=2) + "\n", encoding="utf-8")


def resource_metrics(data, runtimes):
    metrics = {"resource_sampling_errors": len(data["errors"])}
    for role, runtime in runtimes.items():
        samples = [sample for sample in data["samples"] if sample["role"] == role]
        cpu = [sample["cpu_pct_one_core"] for sample in samples]
        memory = [sample["memory_mib"] for sample in samples if sample["memory_mib"] is not None]
        average_cpu = mean(cpu) if cpu else None
        peak_memory = max(memory, default=None)
        cpu_limit = runtime["cpus"] or None
        memory_limit = runtime["memory_bytes"] / 1024**2 or None
        metrics.update({f"{role}_resource_samples": len(samples),
                        f"{role}_avg_cpu_pct_one_core": round(average_cpu, 2) if average_cpu is not None else None,
                        f"{role}_max_cpu_pct_one_core": max(cpu, default=None),
                        f"{role}_max_sampled_memory_mib": peak_memory,
                        f"{role}_cpu_limit_cores": cpu_limit,
                        f"{role}_memory_limit_mib": memory_limit,
                        f"{role}_avg_cpu_pct_of_limit": (round(average_cpu / cpu_limit, 2)
                                                          if average_cpu is not None and cpu_limit else None),
                        f"{role}_max_sampled_memory_pct_of_limit": (round(100 * peak_memory / memory_limit, 2)
                                                                    if peak_memory is not None and memory_limit else None),
                        f"{role}_oom_killed": runtime["oom_killed"]})
    return metrics


def db_io_full_stall_ms(before, after):
    pattern = r"^io\.pressure\nsome [^\n]*\nfull [^\n]*\btotal=(\d+)"
    start = re.search(pattern, before.read_text(encoding="utf-8"), re.MULTILINE)
    end = re.search(pattern, after.read_text(encoding="utf-8"), re.MULTILINE)
    if start is None or end is None:
        return None
    return round((int(end[1]) - int(start[1])) / 1000, 3)
