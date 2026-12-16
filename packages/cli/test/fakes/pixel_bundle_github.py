"""A disposable GitHub Releases API for the protected Pixel publication journey."""
import fcntl
import json
import os
from pathlib import Path
import re
import sys

storage = Path(os.environ["BUNDLE_TEST_GITHUB"])
lock_file = (storage / "github.json.lock").open("w")
fcntl.flock(lock_file, fcntl.LOCK_EX)
state_file = storage / "github.json"
state = json.loads(state_file.read_text())
args = sys.argv[1:]
route = next((arg.removeprefix("repos/AlphaPhone/alpha/") for arg in args if arg.startswith("repos/AlphaPhone/alpha/")), "")
release_id = re.fullmatch(r"releases/(\d+)(?:/assets\?.*)?", route)
step = re.fullmatch(r"actions/jobs/([0-9]+)/steps/([0-9]+)/logs", route)
if step and args[:3] == ["api", "-H", "X-GitHub-Api-Version: 2026-03-10"]:
    sys.stdout.buffer.write((storage / f"job-{step[1]}-step-{step[2]}.log").read_bytes())
    sys.exit(0)


def output(value):
    print(json.dumps(value))


def record(change):
    state["writes"].append(change)
    state_file.write_text(json.dumps(state))


def by_id(number):
    return next(r for r in state["releases"] if r["id"] == int(number))


if args[:3] == ["api", "--method", "POST"] and args[3].startswith("https://uploads.github.com/"):
    import hashlib
    from urllib.parse import parse_qs, urlsplit

    url = urlsplit(args[3])
    source = Path(args[args.index("--input") + 1])
    match = re.fullmatch(r"/repos/AlphaPhone/alpha/releases/(\d+)/assets", url.path)
    assert match and parse_qs(url.query) == {"name": [source.name]}
    assert "Content-Type: application/octet-stream" in args and f"Content-Length: {source.stat().st_size}" in args
    release = by_id(match[1])
    assert release["draft"] and not any(a["name"] == source.name for a in release["assets"])
    interrupt = storage / ("interrupt-" + source.name)
    if interrupt.exists():
        interrupt.unlink()
        state["last"] += 1
        release["assets"].append(dict(id=state["last"], name=source.name, state="starter", size=0, digest=None))
        record("starter:" + source.name)
        sys.exit(2)
    data = source.read_bytes()
    state["last"] += 1
    (storage / str(state["last"])).write_bytes(data)
    release["assets"].append(dict(id=state["last"], name=source.name, state="uploaded", size=len(data), digest="sha256:" + hashlib.sha256(data).hexdigest()))
    if source.name == "alpha-release-bundle.json" and (storage / "publish-on-index-upload").exists():
        (storage / "publish-on-index-upload").unlink()
        release["draft"] = False
    record("upload:" + source.name)
elif args[:2] == ["api", "graphql"] and not any(arg.startswith("tag=") for arg in args):
    import subprocess

    nodes = [dict(databaseId=r["id"], tagName=r["tag_name"], tagCommit={"oid": r["target_commitish"]},
                  isDraft=r["draft"], isPrerelease=r.get("prerelease", False), isLatest=r["id"] == state.get("latest"))
             for r in state["releases"]]
    pages = [{"data": {"repository": {"releases": {"nodes": nodes[i:i + 2]}}}} for i in range(0, len(nodes), 2)]
    for page in pages:
        subprocess.run(["jq", "-c", args[args.index("--jq") + 1]], input=json.dumps(page), text=True, check=True)
elif args[:2] == ["api", "graphql"]:
    tag = next(arg[4:] for arg in args if arg.startswith("tag="))
    nodes = [dict(databaseId=r["id"], tagName=r["tag_name"]) for r in state["releases"]]
    exact = next((row for row in nodes if row["tagName"] == tag), None)
    inventory = dict(nodes=nodes, totalCount=len(nodes), pageInfo=dict(hasNextPage=False, endCursor=None))
    output([dict(data=dict(repository=dict(databaseId=1396333361, release=exact, releases=inventory)))])
elif route.startswith("releases?"):
    import subprocess

    subprocess.run(["jq", "-c", args[args.index("--jq") + 1]], input=json.dumps(state["releases"]), text=True, check=True)
elif route.startswith("git/matching-refs/tags/"):
    tag = route.split("/")[-1]
    if any(not r["draft"] and r["tag_name"] == tag for r in state["releases"]):
        output({"ref": "refs/tags/" + tag})
elif route.startswith("git/ref/tags/"):
    tag = route.split("/")[-1]
    release = next(r for r in state["releases"] if r["tag_name"] == tag)
    output({"object": {"type": "commit", "sha": release["target_commitish"]}})
elif release_id and "/assets?" in route:
    for asset in by_id(release_id[1])["assets"]:
        output(asset)
elif route.startswith("releases/assets/") and "DELETE" in args:
    asset_id = int(route.split("/")[-1])
    [(release, asset)] = [(r, a) for r in state["releases"] for a in r["assets"] if a["id"] == asset_id]
    assert release["draft"] and asset["state"] == "starter" and asset["size"] == 0
    release["assets"].remove(asset)
    record("recover:" + asset["name"])
elif route.startswith("releases/assets/"):
    sys.stdout.buffer.write((storage / route.split("/")[-1]).read_bytes())
elif route.startswith("actions/workflows/ci.yml/runs?"):
    for run in state["runs"]:
        if run["path"] == ".github/workflows/ci.yml" and run["head_sha"] in route and run["conclusion"] == "success":
            output(run)
elif route.startswith("actions/runs/"):
    _, _, run_id, _, attempt = route.split("/")
    output(next(r for r in state["runs"] if r["id"] == int(run_id) and r["run_attempt"] == int(attempt)))
elif route == "releases" and "POST" in args:
    state["last"] += 1
    release = {**json.load(sys.stdin), "id": state["last"], "assets": []}
    state["releases"].append(release)
    record("create:" + release["tag_name"])
    output(release)
elif release_id and "PATCH" not in args:
    output({**by_id(release_id[1]), **state.get("releaseOverride", {})})
elif route == "releases/latest":
    output(by_id(state["latest"]))
elif release_id:
    release = by_id(release_id[1])
    change = json.load(sys.stdin)
    if change.get("make_latest") == "true":
        assert not release["draft"] and not release.get("prerelease")
        state["latest"] = release["id"]
    release.update(change)
    record(("latest:" if set(change) == {"make_latest"} else "publish:") + release["tag_name"])
    output(release)
else:
    raise ValueError("Unexpected GitHub route " + str(args))
