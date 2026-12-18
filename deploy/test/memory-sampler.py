#!/usr/bin/env python3
"""smoke.sh small 전용. 슬라이스와 그 안의 컨테이너가 쓴 메모리의 최댓값을 JSON으로 계속 갱신한다.

사용법: memory-sampler.py <cgroup 폴더> <결과 파일>
anon은 회수할 수 없는 메모리, used는 docker stats처럼 memory.current에서 안 쓰는 파일 캐시를 뺀 값이다(MiB).
"""
import json
import os
import pathlib
import subprocess
import sys
import time

root, output = pathlib.Path(sys.argv[1]), pathlib.Path(sys.argv[2])
names, peaks = {}, {}


def measure(directory):
    stat = dict(line.split() for line in (directory / "memory.stat").read_text().splitlines())
    current = int((directory / "memory.current").read_text())
    return {"anon": int(stat["anon"]), "used": current - int(stat["inactive_file"])}


def name_of(directory):
    container = directory.name.removeprefix("docker-").removesuffix(".scope")
    if container not in names:
        found = subprocess.run(["docker", "inspect", "-f", "{{.Name}}", container], capture_output=True, text=True).stdout
        name = found.strip().lstrip("/").removeprefix("tripbudgetplanner-").removesuffix("-1")
        names[container] = name if name in ("web", "backend", "mysql") else "일회용 컨테이너"
    return names[container]


while True:
    groups = [("전체", root)]
    groups += [(None, directory) for directory in root.glob("docker-*.scope")]
    for name, directory in groups:
        try:
            values = measure(directory)
            name = name or name_of(directory)
        except (OSError, KeyError):
            continue
        peak = peaks.setdefault(name, {"anon": 0, "used": 0})
        for key, value in values.items():
            peak[key] = max(peak[key], value // 1048576)
    temporary = output.with_suffix(".tmp")
    temporary.write_text(json.dumps(peaks, ensure_ascii=False))
    os.replace(temporary, output)
    time.sleep(0.25)
