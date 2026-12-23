"""Read a single Vanessa Automation Allure 2 results directory, offline."""

from collections import defaultdict
import hashlib
import json
from pathlib import Path
import re
import stat
import sys

MAX_FILE = 2 * 1024 * 1024
MAX_RUN = 16 * 1024 * 1024
MAX_REPORT = 64 * 1024 * 1024
UPLOAD_NAME = re.compile(
    r"[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}-attachment\.(png|jpe?g|txt|log)",
    re.IGNORECASE | re.ASCII,
)
STATUS = {"passed": "PASSED", "skipped": "SKIPPED", "failed": "FAILED",
          "broken": "FAILED", "unknown": "FAILED", "pending": "FAILED"}


def configure(env, directory):
    directory.mkdir(mode=0o700)
    # Remove inherited overrides, including the higher-priority base directory.
    keys = {"allurepath", "allurepathbase", "allurecreatereport",
            "КаталогВыгрузкиAllure", "КаталогВыгрузкиAllureБазовый", "ДелатьОтчетВФорматеАллюр"}
    overrides = {("VANESSA_" + key).casefold() for key in keys}
    for key in list(env):
        if key.casefold() in overrides:
            del env[key]
    env.update(ONEQA_ALLURE_DIR=str(directory), VANESSA_allurecreatereport="true",
               VANESSA_allurepath=str(directory), VANESSA_allurepathbase="")


def text(value, limit):
    if not isinstance(value, str) or not value.strip() or "\0" in value:
        raise ValueError("Invalid Allure text")
    # String.length() in the backend measures UTF-16 code units.
    encoded = value.encode("utf-16-le")
    if len(encoded) > limit * 2:
        value = encoded[:(limit - 1) * 2].decode("utf-16-le", errors="ignore") + "…"
    return value


def error_message(item):
    details = item.get("statusDetails") or {}
    message = details.get("message") or details.get("trace")
    if isinstance(message, str) and message.strip():
        return text(message, 4000)
    if item["status"] in {"broken", "pending", "unknown"}:
        return "Allure status: " + item["status"]
    return None


def duration(item):
    start, stop = item.get("start"), item.get("stop")
    if type(start) is int and type(stop) is int and 0 <= start <= stop < 2**63:
        return stop - start
    return None


def feature(result):
    labels = result.get("labels") or []
    for key in ("feature", "suite", "parentSuite"):
        for label in labels:
            if label.get("name") == key and str(label.get("value") or "").strip():
                return text(label["value"], 300)
    return "Vanessa Automation"


def references(item, artifacts):
    for attachment in item.get("attachments") or []:
        name = attachment.get("source")
        if (not isinstance(name, str) or not name.strip() or name in (".", "..")
                or re.search(r"[/\\:\x00-\x1f]", name) or len(name) > 255):
            continue
        if name in artifacts or len(artifacts) >= 50:
            continue
        suffix = Path(name).suffix.lower()
        if suffix in {".png", ".jpg", ".jpeg"}:
            kind = "SCREENSHOT"
        elif suffix in {".log", ".txt"}:
            kind = "LOG"
        else:
            kind = "OTHER"
        artifacts[name] = {"kind": kind, "reference": name}


def scenario(result, before, after):
    external_id = text(result["uuid"], 200)
    if external_id != result["uuid"]:
        raise ValueError("Allure UUID too long")
    steps, artifacts = [], {}
    references(result, artifacts)

    def visit(items, prefix="", depth=0):
        if depth > 64:
            raise ValueError("Allure steps nested too deeply")
        for item in items or []:
            if len(steps) >= 1000:
                raise ValueError("Too many Allure steps")
            name = text(item["name"], 2000)
            steps.append({"index": len(steps), "text": text(prefix + "  " * depth + name, 2000),
                          "status": STATUS[item["status"]], "durationMs": duration(item),
                          "errorMessage": error_message(item)})
            references(item, artifacts)
            visit(item.get("steps"), prefix, depth + 1)

    visit(before, "[Before] ")
    visit(result.get("steps"))
    visit(after, "[After] ")
    return {"externalId": external_id, "featureName": feature(result),
            "scenarioName": text(result["name"], 300), "status": STATUS[result["status"]],
            "errorMessage": error_message(result), "steps": steps,
            "artifacts": list(artifacts.values())}


def regular_size(path):
    info = path.lstat()
    if (not stat.S_ISREG(info.st_mode) or info.st_nlink != 1
            or getattr(info, "st_file_attributes", 0) & stat.FILE_ATTRIBUTE_REPARSE_POINT):
        raise ValueError("Expected a private regular file")
    return info.st_size


def check_directory(directory):
    info = directory.lstat()
    if (not stat.S_ISDIR(info.st_mode)
            or getattr(info, "st_file_attributes", 0) & stat.FILE_ATTRIBUTE_REPARSE_POINT):
        raise ValueError("Invalid Allure directory")


def read_results(directory):
    check_directory(directory)
    total = 0
    before, after = defaultdict(list), defaultdict(list)
    results = {}
    for path in sorted(directory.iterdir()):
        if not path.name.endswith(("-result.json", "-container.json")):
            continue
        total += regular_size(path)
        if total > MAX_REPORT:
            raise ValueError("Allure report exceeds the worker limit")
        item = json.loads(path.read_text(encoding="utf-8-sig"))
        if path.name.endswith("-container.json"):
            for child in item["children"]:
                before[child].extend(item.get("befores") or [])
                after[child].extend(item.get("afters") or [])
        else:
            if item["uuid"] in results:
                raise ValueError("Duplicate Allure UUID")
            results[item["uuid"]] = item
    if not results:
        raise ValueError("No Allure results")
    ordered = sorted(results.values(), key=lambda item: (item.get("start") or 0, item["uuid"]))
    return [scenario(item, before[item["uuid"]], after[item["uuid"]]) for item in ordered]


def attachment_bytes(directory, name):
    """Only locally generated Allure basenames qualify, including on replay."""
    if not UPLOAD_NAME.fullmatch(name):
        raise ValueError("Unsupported attachment name")
    check_directory(directory)
    path = directory / name
    if not 0 < regular_size(path) <= MAX_FILE:
        raise ValueError("Invalid attachment size")
    with path.open("rb") as source:
        data = source.read(MAX_FILE + 1)
    if not 0 < len(data) <= MAX_FILE:
        raise ValueError("Invalid attachment size")
    extension = path.suffix.lower()
    if extension == ".png":
        if not data.startswith(b"\x89PNG\r\n\x1a\n"):
            raise ValueError("Invalid PNG")
    elif extension in (".jpg", ".jpeg"):
        if not data.startswith(b"\xff\xd8\xff"):
            raise ValueError("Invalid JPEG")
    else:
        data.decode("utf-8")
    return data


def plan_uploads(directory, scenarios):
    budget = MAX_RUN
    uploads = {}
    for item in scenarios:
        files = {}
        for artifact in item["artifacts"]:
            name = artifact["reference"]
            if not UPLOAD_NAME.fullmatch(name):
                continue
            try:
                data = attachment_bytes(directory, name)
                if len(data) > budget:
                    raise ValueError("Upload budget exceeded")
            except (OSError, ValueError):
                print("Keeping an unavailable or oversized attachment as a reference.", file=sys.stderr)
                continue
            files[name] = hashlib.sha256(data).hexdigest()
            budget -= len(data)
        if files:
            uploads[item["externalId"]] = files
    return uploads
