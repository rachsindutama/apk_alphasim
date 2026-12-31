#!/usr/bin/env python3
"""AlphaSim Direct Transfer watch-folder sync client (JPG-only, zero dependencies).

Polls AlphaSim's in-memory delta feed (/api/feed) and downloads full-res JPEGs
with HTTP 206 Range auto-resume into a local folder suitable for Lightroom Auto
Import or Capture One Hot Folder.

Example:
    python3 tools/alphasim_sync.py --host 192.168.122.1 --out ./alphasim_sync
"""

import argparse
import json
import os
import sys
import time
import urllib.error
import urllib.parse
import urllib.request


CHUNK_SIZE = 65536
HTTP_TIMEOUT = 15


def sanitize_filename(name):
    base = os.path.basename(name or "photo.jpg").strip()
    if not base or base in (".", ".."):
        return "photo.jpg"
    bad = '<>:"/\\|?*\x00'
    cleaned = "".join("_" if ch in bad else ch for ch in base)
    return cleaned or "photo.jpg"


def resolve_target_path(out_dir, name, expected_size):
    """Returns (final_path, already_complete)."""
    safe = sanitize_filename(name)
    candidate = os.path.join(out_dir, safe)
    if os.path.exists(candidate):
        if expected_size is None or expected_size <= 0 or os.path.getsize(candidate) == expected_size:
            return candidate, True
        stem, ext = os.path.splitext(safe)
        idx = 2
        while True:
            alt = os.path.join(out_dir, f"{stem}_{idx}{ext}")
            if not os.path.exists(alt):
                return alt, False
            if os.path.getsize(alt) == expected_size:
                return alt, True
            idx += 1
    return candidate, False


def fetch_json(url, timeout=HTTP_TIMEOUT):
    req = urllib.request.Request(url, headers={"Accept": "application/json", "Connection": "close"})
    with urllib.request.urlopen(req, timeout=timeout) as resp:
        raw = resp.read().decode("utf-8", errors="replace")
        return json.loads(raw)


def parse_retry_after(headers, default_sec=2.5):
    if not headers:
        return default_sec
    val = headers.get("Retry-After")
    if not val:
        return default_sec
    try:
        return max(0.5, min(30.0, float(val.strip())))
    except ValueError:
        return default_sec


def parse_total_from_content_range(value):
    # e.g. "bytes 100-199/500"
    if not value or "/" not in value:
        return None
    total_str = value.rsplit("/", 1)[-1].strip()
    if total_str == "*":
        return None
    try:
        return int(total_str)
    except ValueError:
        return None


def download_with_resume(base_url, entry, out_dir, poll_interval, max_retries=None):
    rel_path = entry.get("p", "")
    name = entry.get("n") or os.path.basename(rel_path)
    expected_size = entry.get("s")
    if isinstance(expected_size, str):
        try:
            expected_size = int(expected_size)
        except ValueError:
            expected_size = None
    if expected_size is not None and expected_size <= 0:
        expected_size = None

    final_path, done = resolve_target_path(out_dir, name, expected_size)
    if done:
        return True, "exists", final_path

    part_dir = out_dir
    part_path = os.path.join(part_dir, f".{os.path.basename(final_path)}.part")
    url = f"{base_url}/file?p={urllib.parse.quote(rel_path, safe='')}&dl=1&sync=1"

    attempts = 0
    while max_retries is None or attempts < max_retries:
        attempts += 1
        offset = os.path.getsize(part_path) if os.path.exists(part_path) else 0
        if expected_size is not None and offset > expected_size:
            try:
                os.remove(part_path)
            except OSError:
                pass
            offset = 0

        if expected_size is not None and offset == expected_size:
            os.replace(part_path, final_path)
            return True, "downloaded", final_path

        headers = {"Connection": "close"}
        if offset > 0:
            headers["Range"] = f"bytes={offset}-"

        req = urllib.request.Request(url, headers=headers)
        try:
            with urllib.request.urlopen(req, timeout=HTTP_TIMEOUT) as resp:
                status = getattr(resp, "status", resp.getcode())
                total_len = expected_size
                mode = "ab"
                if status == 206:
                    cr_total = parse_total_from_content_range(resp.headers.get("Content-Range"))
                    if cr_total is not None:
                        total_len = cr_total
                    mode = "ab"
                elif status == 200:
                    cl = resp.headers.get("Content-Length")
                    if cl:
                        try:
                            total_len = int(cl.strip())
                        except ValueError:
                            pass
                    offset = 0
                    mode = "wb"
                else:
                    time.sleep(poll_interval)
                    continue

                written = offset
                with open(part_path, mode) as fh:
                    while True:
                        chunk = resp.read(CHUNK_SIZE)
                        if not chunk:
                            break
                        fh.write(chunk)
                        written += len(chunk)

                if total_len is None or written == total_len:
                    os.replace(part_path, final_path)
                    return True, "downloaded", final_path

                print(f"[resume] {os.path.basename(final_path)} paused at {written}/{total_len} bytes, retrying...")
                time.sleep(1.0)
                continue

        except urllib.error.HTTPError as e:
            if e.code == 416:
                cur_sz = os.path.getsize(part_path) if os.path.exists(part_path) else 0
                if expected_size is not None and cur_sz == expected_size:
                    os.replace(part_path, final_path)
                    return True, "downloaded", final_path
                try:
                    os.remove(part_path)
                except OSError:
                    pass
                time.sleep(0.5)
                continue
            if e.code == 503:
                wait_s = parse_retry_after(e.headers, default_sec=max(1.5, poll_interval))
                print(f"[wait] camera busy/guard ({e.code}) for {os.path.basename(final_path)}, retry in {wait_s:.1f}s")
                time.sleep(wait_s)
                continue
            if e.code in (403, 404):
                print(f"[skip] {os.path.basename(final_path)} returned HTTP {e.code}")
                return False, f"http_{e.code}", final_path
            print(f"[warn] HTTP {e.code} on {os.path.basename(final_path)}, retrying...")
            time.sleep(poll_interval)
        except (urllib.error.URLError, TimeoutError, OSError) as e:
            print(f"[resume] connection drop on {os.path.basename(final_path)} ({e}), retrying...")
            time.sleep(poll_interval)

    return False, "max_retries", final_path


def run_sync(host, port, out_dir, poll_interval, sync_all=False):
    base_url = f"http://{host}:{port}"
    os.makedirs(out_dir, exist_ok=True)
    print(f"AlphaSim Sync -> {base_url}  ==>  {os.path.abspath(out_dir)}")

    seq = 0
    inited = False
    pending = []
    queued_keys = set()
    last_state = None

    while True:
        try:
            if not inited:
                feed = fetch_json(f"{base_url}/api/feed?init=1")
                seq = int(feed.get("seq", 0))
                inited = True
                print(f"[connected] feed seq={seq}, battery={feed.get('battery', -1)}%, state={feed.get('state', 'idle')}")
                if sync_all:
                    existing = fetch_json(f"{base_url}/api/list?fresh=1")
                    photos = [x for x in (existing or []) if x.get("k") == "photo"]
                    photos.reverse()
                    for item in photos:
                        key = f"{item.get('p')}:{item.get('s')}"
                        if key not in queued_keys:
                            queued_keys.add(key)
                            pending.append(item)
                    if photos:
                        print(f"[queue] {len(photos)} existing JPG(s) queued (--all)")
            else:
                feed = fetch_json(f"{base_url}/api/feed?since={seq}")
                new_seq = feed.get("seq")
                if isinstance(new_seq, int) and new_seq >= seq:
                    seq = new_seq
                state = feed.get("state", "idle")
                batt = feed.get("battery", -1)
                if state != last_state:
                    last_state = state
                    batt_txt = f" ({batt}%)" if isinstance(batt, int) and batt >= 0 else ""
                    print(f"[state] {state}{batt_txt}")
                for item in feed.get("items") or []:
                    if item.get("k") != "photo":
                        continue
                    key = f"{item.get('p')}:{item.get('s')}"
                    if key not in queued_keys:
                        queued_keys.add(key)
                        pending.append(item)
                        print(f"[new] {item.get('n')} ({item.get('s', 0)} bytes)")

            while pending:
                state_check = fetch_json(f"{base_url}/api/feed?since={seq}")
                st = state_check.get("state", "idle")
                if isinstance(state_check.get("seq"), int) and state_check["seq"] >= seq:
                    seq = state_check["seq"]
                for new_item in state_check.get("items") or []:
                    if new_item.get("k") != "photo":
                        continue
                    key = f"{new_item.get('p')}:{new_item.get('s')}"
                    if key not in queued_keys:
                        queued_keys.add(key)
                        pending.append(new_item)
                        print(f"[new] {new_item.get('n')} ({new_item.get('s', 0)} bytes)")
                if st in ("paused_shooting", "paused_battery", "off"):
                    if st != last_state:
                        last_state = st
                        print(f"[pause] waiting ({st})...")
                    break
                cur = pending[0]
                ok, reason, path = download_with_resume(base_url, cur, out_dir, poll_interval)
                if ok:
                    pending.pop(0)
                    print(f"[{reason}] {path}")
                elif reason.startswith("http_"):
                    pending.pop(0)
                else:
                    break

        except (urllib.error.URLError, TimeoutError, OSError, ValueError) as e:
            if last_state != "disconnected":
                last_state = "disconnected"
                print(f"[offline] waiting for camera ({e})...")

        time.sleep(poll_interval)


def main():
    parser = argparse.ArgumentParser(description="AlphaSim JPG-only wireless watch-folder sync")
    parser.add_argument("--host", required=True, help="Camera IP address (e.g. 192.168.122.1)")
    parser.add_argument("--port", type=int, default=8080, help="Camera HTTP port (default: 8080)")
    parser.add_argument("--out", default="./alphasim_sync", help="Output folder (default: ./alphasim_sync)")
    parser.add_argument("--poll", type=float, default=2.0, help="Poll interval in seconds (default: 2.0)")
    parser.add_argument("--all", action="store_true", help="Also download existing JPGs before live sync")
    args = parser.parse_args()

    poll_s = max(0.8, args.poll)
    try:
        run_sync(args.host, args.port, args.out, poll_s, sync_all=args.all)
    except KeyboardInterrupt:
        print("\nStopped.")
        sys.exit(0)


if __name__ == "__main__":
    main()

