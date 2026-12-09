#!/usr/bin/env python3
"""夜听打标台后端：读数据集、波形播放、人工标注、切割、导出训练清单。

启动：
    python tools/labeler/server.py <数据集目录> [端口]
    python tools/labeler/server.py nightear-dataset-20261207-1022 8765

然后浏览器打开 http://127.0.0.1:8765
标注写到数据集目录的 labels.json，不改动原始 WAV 和 manifest.tsv。
"""
import os, sys, json, csv, wave, shutil, datetime
from http.server import ThreadingHTTPServer, BaseHTTPRequestHandler
from urllib.parse import urlparse, parse_qs

LABELS = ["snore", "grind", "voice", "other", "turn"]
NAMES = {"snore": "鼾声", "grind": "磨牙", "voice": "人声", "other": "其他", "turn": "翻身"}
MIN_SEG_MS = 1200

PORT = int(sys.argv[2]) if len(sys.argv) > 2 else 8765
# 数据集父目录：默认取 NightEar 项目根，可用第三个参数或环境变量覆盖
LABELER_BASE = os.path.abspath(sys.argv[3]) if len(sys.argv) > 3 else \
    os.environ.get("LABELER_BASE", os.path.dirname(os.path.dirname(os.path.dirname(__file__))))
ROOT = None
CLIPS = TRASH = STATE_FILE = None


def set_root(path):
    """切换当前数据集，重建所有派生路径。"""
    global ROOT, CLIPS, TRASH, STATE_FILE
    p = os.path.abspath(path)
    if not os.path.isdir(os.path.join(p, "clips")):
        raise ValueError("目录里没有 clips/：" + p)
    ROOT, CLIPS = p, os.path.join(p, "clips")
    TRASH = os.path.join(p, ".trash")
    STATE_FILE = os.path.join(p, "labels.json")


def list_datasets():
    """列出父目录下所有带 clips/ 的数据集，最新的排前面。"""
    out = []
    if not os.path.isdir(LABELER_BASE):
        return out
    for name in os.listdir(LABELER_BASE):
        p = os.path.join(LABELER_BASE, name)
        if not os.path.isdir(os.path.join(p, "clips")):
            continue
        n = len([f for f in os.listdir(os.path.join(p, "clips")) if f.lower().endswith(".wav")])
        labeled = os.path.exists(os.path.join(p, "manifest.labeled.tsv"))
        out.append({"name": name, "clips": n, "labeled": labeled,
                    "mtime": os.path.getmtime(p)})
    out.sort(key=lambda x: -x["mtime"])
    return out


if len(sys.argv) > 1:
    set_root(sys.argv[1])
else:
    ds = list_datasets()
    if not ds:
        print("用法: python tools/labeler/server.py <数据集目录> [端口] [父目录]")
        print("或先放一个含 clips/ 的数据集到 " + LABELER_BASE)
        sys.exit(1)
    set_root(os.path.join(LABELER_BASE, ds[0]["name"]))


def load_state():
    if STATE_FILE is None:
        return {"overrides": {}, "cuts": {}}
    if os.path.exists(STATE_FILE):
        with open(STATE_FILE, encoding="utf-8") as f:
            return json.load(f)
    return {"overrides": {}, "cuts": {}}


def save_state(s):
    tmp = STATE_FILE + ".tmp"
    with open(tmp, "w", encoding="utf-8") as f:
        json.dump(s, f, ensure_ascii=False, indent=2)
    os.replace(tmp, STATE_FILE)


def read_manifest():
    with open(os.path.join(ROOT, "manifest.tsv"), encoding="utf-8") as f:
        return list(csv.DictReader(f, delimiter="\t"))


PRED_FILES = ("infer.tsv", "infer结果.tsv", "predictions.tsv")


def prediction_file():
    for name in PRED_FILES:
        p = os.path.join(ROOT, name)
        if os.path.isfile(p):
            return p
    return None


def read_predictions():
    """读 infer.py 的输出：{file: (p_grind, pred)}，找不到返回空。"""
    path = prediction_file()
    if not path:
        return {}
    out = {}
    with open(path, encoding="utf-8") as f:
        for r in csv.DictReader(f, delimiter="\t"):
            try:
                out[r["file"]] = (float(r["p_grind"]), r["pred"])
            except (ValueError, KeyError):
                continue
    return out


def night_of(time_str, plus_ms=0):
    t = datetime.datetime.fromisoformat(time_str)
    if plus_ms:
        t += datetime.timedelta(milliseconds=plus_ms)
    d = t.date()
    if t.hour < 12:
        d -= datetime.timedelta(days=1)
    return d.isoformat(), t.isoformat(timespec="milliseconds")


def build_clips():
    state = load_state()
    rows = read_manifest()
    preds = read_predictions()
    by_id = {r["clip_id"]: r for r in rows}
    out = []
    cut_parents = set(state["cuts"].keys())

    def pred_of(name):
        p = preds.get(name)
        return (None, None) if p is None else p


    for r in rows:
        if r["clip_id"] in cut_parents:
            continue
        o = state["overrides"].get(r["clip_id"], {})
        mp, mlab = pred_of(r["file"])
        out.append({
            "id": r["clip_id"], "file": r["file"],
            "time": r["time"], "night": r["night"],
            "duration_ms": int(r["duration_ms"]),
            "auto_label": LABELS.index(r["auto_label"]) if r["auto_label"] in LABELS else 3,
            "label": o.get("label"), "starred": bool(o.get("star", False)),
            "deleted": bool(o.get("deleted", False)), "skip": bool(o.get("skip", False)),
            "cut": False, "parent": None,
            "model_p": mp, "model_label": mlab,
        })

    for pid, c in state["cuts"].items():
        parent = by_id.get(pid)
        if not parent:
            continue
        for side in ("left", "right"):
            seg = c[side]
            o = state["overrides"].get(seg["id"], {})
            mp, mlab = pred_of(seg["file"])
            out.append({
                "id": seg["id"], "file": seg["file"],
                "time": seg["time"], "night": seg["night"],
                "duration_ms": seg["duration_ms"],
                "auto_label": LABELS.index(parent["auto_label"]) if parent["auto_label"] in LABELS else 3,
                "label": o.get("label", seg["label"]), "starred": bool(o.get("star", False)),
                "deleted": bool(o.get("deleted", False)), "skip": bool(o.get("skip", False)),
                "cut": True, "parent": pid,
                "model_p": mp, "model_label": mlab,
            })

    out.sort(key=lambda x: x["time"])
    return out, state


def safe_file(name):
    return os.path.basename(name)


def split_wav(src_name, at_ms, left_label, right_label, parent):
    src = os.path.join(CLIPS, safe_file(src_name))
    with wave.open(src, "rb") as w:
        params = w.getparams()
        rate = w.getframerate()
        raw = w.readframes(w.getnframes())
    nch, sw = params.nchannels, params.sampwidth
    frame = int(at_ms / 1000.0 * rate)
    raw_l, raw_r = raw[:frame * nch * sw], raw[frame * nch * sw:]
    if len(raw_l) < int(MIN_SEG_MS / 1000.0 * rate) * nch * sw or \
       len(raw_r) < int(MIN_SEG_MS / 1000.0 * rate) * nch * sw:
        return None

    pid = parent["clip_id"]
    segs = []
    for i, (data, lab) in enumerate(((raw_l, left_label), (raw_r, right_label))):
        sid = "%sp%d" % (pid, i)
        name = "%s_%s.wav" % (sid, LABELS[lab])
        dst = os.path.join(CLIPS, name)
        with wave.open(dst, "wb") as w:
            w.setnchannels(nch); w.setsampwidth(sw); w.setframerate(rate)
            w.writeframes(data)
        offset = 0 if i == 0 else at_ms
        night, tm = night_of(parent["time"], offset)
        segs.append({"id": sid, "file": name, "label": lab,
                     "time": tm, "night": night,
                     "duration_ms": int(len(data) / (rate * nch * sw) * 1000)})
    return segs


class Handler(BaseHTTPRequestHandler):
    def log_message(self, *a):
        pass

    def send_json(self, obj, code=200):
        b = json.dumps(obj, ensure_ascii=False).encode("utf-8")
        self.send_response(code)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Content-Length", str(len(b)))
        self.end_headers()
        self.wfile.write(b)

    def body(self):
        n = int(self.headers.get("Content-Length", 0))
        return json.loads(self.rfile.read(n) or b"{}")

    def do_GET(self):
        u = urlparse(self.path)
        if u.path == "/":
            with open(os.path.join(os.path.dirname(__file__), "index.html"), "rb") as f:
                b = f.read()
            self.send_response(200)
            self.send_header("Content-Type", "text/html; charset=utf-8")
            self.send_header("Content-Length", str(len(b)))
            self.end_headers()
            self.wfile.write(b)
        elif u.path == "/api/state":
            clips, state = build_clips()
            self.send_json({"clips": clips, "root": ROOT,
                            "datasets": list_datasets(),
                            "has_model": prediction_file() is not None,
                            "min_seg_ms": MIN_SEG_MS,
                            "names": NAMES, "labels": LABELS})
        elif u.path == "/api/datasets":
            self.send_json({"current": ROOT, "datasets": list_datasets()})
        elif u.path == "/api/wav":
            name = safe_file(parse_qs(u.query).get("file", [""])[0])
            path = os.path.join(CLIPS, name)
            if not os.path.isfile(path):
                path = os.path.join(TRASH, name)
            if not os.path.isfile(path):
                self.send_error(404); return
            with open(path, "rb") as f:
                b = f.read()
            self.send_response(200)
            self.send_header("Content-Type", "audio/wav")
            self.send_header("Content-Length", str(len(b)))
            self.end_headers()
            self.wfile.write(b)
        else:
            self.send_error(404)

    def do_POST(self):
        u = urlparse(self.path)
        d = self.body()

        if u.path == "/api/switch":
            name = os.path.basename(d.get("name", ""))
            try:
                set_root(os.path.join(LABELER_BASE, name))
            except ValueError as e:
                self.send_json({"error": str(e)}, 400); return
            self.send_json({"ok": True, "root": ROOT}); return

        state = load_state()

        if u.path == "/api/label":
            lab = d.get("label")
            if lab is not None and (not isinstance(lab, int) or lab < 0 or lab > len(LABELS)-1):
                self.send_json({"error": "非法标签"}, 400); return
            o = state["overrides"].setdefault(d["id"], {})
            if lab is None:
                o.pop("label", None)
            else:
                o["label"] = lab
            save_state(state)
            self.send_json({"ok": True})

        elif u.path == "/api/star":
            o = state["overrides"].setdefault(d["id"], {})
            o["star"] = bool(d.get("star"))
            save_state(state)
            self.send_json({"ok": True})

        elif u.path == "/api/cut":
            rows = {r["clip_id"]: r for r in read_manifest()}
            parent = rows.get(d["id"])
            if not parent:
                self.send_json({"error": "找不到原片段"}, 404); return
            segs = split_wav(parent["file"], int(d["at_ms"]),
                             int(d["left_label"]), int(d["right_label"]), parent)
            if not segs:
                self.send_json({"error": "任一段短于 %d 毫秒，请移动切点" % MIN_SEG_MS}, 400)
                return
            state["cuts"][d["id"]] = {"at_ms": int(d["at_ms"]),
                                       "left": segs[0], "right": segs[1]}
            save_state(state)
            self.send_json({"ok": True, "segments": segs})

        elif u.path == "/api/undo_cut":
            c = state["cuts"].pop(d["id"], None)
            if c:
                for side in ("left", "right"):
                    try:
                        os.remove(os.path.join(CLIPS, c[side]["file"]))
                    except OSError:
                        pass
                state["overrides"].pop(c["left"]["id"], None)
                state["overrides"].pop(c["right"]["id"], None)
            save_state(state)
            self.send_json({"ok": True})

        elif u.path in ("/api/delete", "/api/restore"):
            clips, _ = build_clips()
            hit = next((c for c in clips if c["id"] == d["id"]), None)
            if not hit:
                self.send_json({"error": "找不到片段"}, 404); return
            restore = u.path == "/api/restore"
            src = os.path.join(TRASH if restore else CLIPS, safe_file(hit["file"]))
            dst = os.path.join(CLIPS if restore else TRASH, safe_file(hit["file"]))
            if os.path.isfile(src):
                os.makedirs(os.path.dirname(dst), exist_ok=True)
                if os.path.exists(dst):
                    os.remove(dst)
                shutil.move(src, dst)
            o = state["overrides"].setdefault(d["id"], {})
            o["deleted"] = not restore
            save_state(state)
            self.send_json({"ok": True, "deleted": not restore})

        elif u.path == "/api/skip":
            o = state["overrides"].setdefault(d["id"], {})
            o["skip"] = bool(d.get("skip"))
            save_state(state)
            self.send_json({"ok": True, "skip": o["skip"]})

        elif u.path == "/api/export":
            all_clips, _ = build_clips()
            deleted = [c for c in all_clips if c["deleted"]]
            clips = [c for c in all_clips if not c["deleted"]]
            cols = ["clip_id", "time", "night", "duration_ms", "auto_label",
                    "human_label", "final_label", "label_source", "starred",
                    "exclude", "active_s", "low_ratio", "pitch_ratio", "high_ratio",
                    "volume_cv", "file"]
            base = {r["clip_id"]: r for r in read_manifest()}
            with open(os.path.join(ROOT, "manifest.labeled.tsv"), "w",
                      encoding="utf-8", newline="") as f:
                w = csv.DictWriter(f, fieldnames=cols, delimiter="\t")
                w.writeheader()
                for c in clips:
                    src = base.get(c["id"], {})
                    lab = c["label"] if c["label"] is not None else c["auto_label"]
                    w.writerow({
                        "clip_id": c["id"], "time": c["time"], "night": c["night"],
                        "duration_ms": c["duration_ms"], "auto_label": LABELS[c["auto_label"]],
                        "human_label": LABELS[c["label"]] if c["label"] is not None else "",
                        "final_label": LABELS[lab],
                        "label_source": "human" if c["label"] is not None else "auto",
                        "starred": "true" if c["starred"] else "false",
                        "exclude": "true" if c["skip"] else "false",
                        "active_s": src.get("active_s", ""), "low_ratio": src.get("low_ratio", ""),
                        "pitch_ratio": src.get("pitch_ratio", ""), "high_ratio": src.get("high_ratio", ""),
                        "volume_cv": src.get("volume_cv", ""), "file": c["file"],
                    })
            human = sum(1 for c in clips if c["label"] is not None)
            skipped = sum(1 for c in clips if c["skip"])
            self.send_json({"ok": True, "path": os.path.join(ROOT, "manifest.labeled.tsv"),
                            "clips": len(clips), "human": human,
                            "skipped": skipped, "deleted": len(deleted)})
        else:
            self.send_error(404)


if __name__ == "__main__":
    print("夜听打标台: http://127.0.0.1:%d" % PORT)
    print("数据集: %s" % ROOT)
    ThreadingHTTPServer(("127.0.0.1", PORT), Handler).serve_forever()
