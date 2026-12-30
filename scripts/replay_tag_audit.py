#!/usr/bin/env python3
"""Replay real local metadata policies from a source checkout or source bundle.
Requires Java + kotlinc on PATH; no external Python packages or network.
Do not commit private inputs/outputs. The export only contains tracks with
findings, and some raw fields are absent. Compare candidate to host baseline,
not directly to the device's full-catalogue count.
"""
import argparse, base64, collections, json, pathlib, re, subprocess, tempfile, zipfile

FILES = ["MetadataTextRules.kt","TagAuditArtistEvidence.kt","TagAuditCreditRules.kt","TagAuditGenrePolicy.kt","TagAuditImportPolicy.kt","TagAuditPolicy.kt","TagAuditRecordingEvidence.kt","TagAuditRemixRules.kt","TagAuditTextCleanup.kt","TagReviewPolicy.kt","GenreOnlinePolicy.kt","ExternalGenrePolicy.kt"]
def enc(value):
    return base64.b64encode(str(value).encode()).decode()

def read_export(path):
    with zipfile.ZipFile(path) as z, z.open("tag-review.jsonl") as stream:
        header = json.loads(next(stream))
        rows = [json.loads(line) for line in stream if line.strip()]
    return header, rows

def replay(root, rows, runner):
    src = root / "app/src/main/java/io/github/alagga/gonesmart"
    tracks = {}
    for r in rows:
        t = tracks.setdefault(str(r["id"]), [str(r["id"]),r["filename"],r["title"],r["artist"],r["album"],"","",0,"false"])
        if r["field"] == "Album artist": t[5] = r["before"]
        if r["field"] == "Composer": t[6] = r["before"]
        if r["field"] == "Year":
            t[7],t[8] = r["before"] or 0,"true"
    with tempfile.TemporaryDirectory(prefix="tag-replay-") as work:
        work = pathlib.Path(work)
        # Extract the production DTO declaration; the network client itself
        # is deliberately not loaded or executed.
        dto = re.search(r"^data class LastFmGenreTag\([^\n]+\)$",(src/"LastFmClient.kt").read_text(),re.M)
        if not dto: raise RuntimeError("LastFmGenreTag declaration changed")
        stub = work/"GenreTag.kt"
        stub.write_text("package io.github.alagga.gonesmart\n"+dto[0]+"\n")
        jar = work/"replay.jar"
        subprocess.run(["kotlinc",*[str(src/f) for f in FILES],str(stub),str(runner),"-include-runtime","-d",str(jar)],check=True)
        data = "\n".join("\t".join(map(enc,t)) for t in tracks.values())+"\n"
        run = subprocess.run(["java","-Xmx1500m","-jar",str(jar)],input=data,text=True,capture_output=True,check=True)
    results = {}
    for line in run.stdout.splitlines():
        ident,field,category,proposed,reason = [base64.b64decode(v).decode() for v in line.split("\t")]
        results[(ident,field)] = dict(id=ident,field=field,category=category,proposed=proposed,reason=reason)
    return results

def main():
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument("export",type=pathlib.Path)
    parser.add_argument("--source",type=pathlib.Path,required=True)
    parser.add_argument("--baseline",type=pathlib.Path)
    parser.add_argument("--output",type=pathlib.Path,required=True)
    args=parser.parse_args()
    h,rows=read_export(args.export)
    runner=pathlib.Path(__file__).with_name("TagAuditReplay.kt")
    current=replay(args.source,rows,runner)
    baseline=replay(args.baseline,rows,runner) if args.baseline else {(str(r["id"]),r["field"]):r for r in rows}
    keys=set(current)|set(baseline)
    delta=[]
    for k in sorted(keys):
        before,after=baseline.get(k),current.get(k)
        if ((before or {}).get("category"),(before or {}).get("proposed") or "") != ((after or {}).get("category"),(after or {}).get("proposed") or ""):
            delta.append(dict(id=k[0],field=k[1],before=before,after=after))
    print("Device catalogue:",h["tracks"],"Export tracks:",len({r["id"] for r in rows}))
    print("Baseline",dict(collections.Counter(r["category"] for r in baseline.values())))
    print("Candidate",dict(collections.Counter(r["category"] for r in current.values())))
    print("Review transitions",dict(collections.Counter((d["before"] or {}).get("category","NONE")+" -> "+(d["after"] or {}).get("category","NONE") for d in delta if "REVIEW" in ((d["before"] or {}).get("category"),(d["after"] or {}).get("category")))))
    args.output.write_text(json.dumps({"header":h,"baseline":[*baseline.values()],"candidate":[*current.values()],"delta":delta},ensure_ascii=False))
if __name__=="__main__": main()
