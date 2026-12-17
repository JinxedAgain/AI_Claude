#!/usr/bin/env python3
"""Forward new posts from one Discord channel to a friend's DMs.

Runs once and exits (meant for a systemd timer or cron). It remembers the
last message it forwarded, so running it several times a morning never
sends anything twice.

Uses YOUR account's token, because the source channel is private to you.
Discord's terms forbid automating user accounts; this is at your own risk.

Config comes from environment variables (see forwarder.env.example):
  DISCORD_TOKEN      your account token (keep it secret)
  SOURCE_CHANNEL_ID  the private channel to read
  FRIEND_USER_ID     who to DM
  STATE_FILE         optional; where the last forwarded message ID is kept
"""
import argparse
import json
import os
import sys
import time
from datetime import datetime, timedelta, timezone
from pathlib import Path

import requests

API = "https://discord.com/api/v10"
MAX_LEN = 2000
MAX_UPLOAD = 10 * 1024 * 1024  # non-Nitro upload limit


def env(name, default=None):
    value = os.environ.get(name, default)
    if value is None:
        sys.exit(f"Missing environment variable {name}")
    return value.strip()


class Discord:
    def __init__(self, token):
        self.s = requests.Session()
        self.s.headers["Authorization"] = token

    def call(self, method, path, **kw):
        for _ in range(5):
            r = self.s.request(method, API + path, timeout=30, **kw)
            if r.status_code == 429:
                time.sleep(float(r.json().get("retry_after", 2)) + 0.5)
                continue
            if r.status_code == 401:
                sys.exit("Discord rejected the token (401). Get a fresh one.")
            r.raise_for_status()
            return r.json() if r.content else None
        sys.exit(f"Rate-limited too many times on {path}")


def snowflake_from_time(dt):
    """Smallest Discord message ID that could have been sent at dt."""
    return str((int(dt.timestamp() * 1000) - 1420070400000) << 22)


def new_messages(dc, channel_id, after_id):
    msgs = []
    while True:
        batch = dc.call("GET", f"/channels/{channel_id}/messages",
                        params={"after": after_id, "limit": 100})
        if not batch:
            break
        msgs.extend(batch)
        after_id = max(batch, key=lambda m: int(m["id"]))["id"]
        if len(batch) < 100:
            break
    return sorted(msgs, key=lambda m: int(m["id"]))


def message_text(m):
    name = m["author"].get("global_name") or m["author"]["username"]
    parts = [f"**{name}** in the daily channel:"]
    if m.get("content"):
        parts.append(m["content"])
    for e in m.get("embeds", []):  # bot posts often put everything in embeds
        for key in ("title", "description"):
            if e.get(key):
                parts.append(e[key])
        for f in e.get("fields", []):
            parts.append(f"**{f.get('name', '')}**\n{f.get('value', '')}")
        if e.get("url"):
            parts.append(e["url"])
    return "\n".join(parts)


def chunks(text):
    while text:
        if len(text) <= MAX_LEN:
            yield text
            return
        cut = text.rfind("\n", 0, MAX_LEN)
        cut = cut if cut > 0 else MAX_LEN
        yield text[:cut]
        text = text[cut:].lstrip("\n")


def forward(dc, dm_id, m):
    pieces = list(chunks(message_text(m)))
    for piece in pieces[:-1]:
        dc.call("POST", f"/channels/{dm_id}/messages", json={"content": piece})

    files, links = [], []
    for a in m.get("attachments", []):
        if a.get("size", 0) <= MAX_UPLOAD:
            data = requests.get(a["url"], timeout=60).content
            files.append((f"files[{len(files)}]", (a["filename"], data)))
        else:
            links.append(a["url"])
    last = pieces[-1] if pieces else ""
    if links:
        last += "\n" + "\n".join(links)

    if files:
        dc.call("POST", f"/channels/{dm_id}/messages",
                data={"payload_json": json.dumps({"content": last[:MAX_LEN]})},
                files=files)
    else:
        dc.call("POST", f"/channels/{dm_id}/messages", json={"content": last[:MAX_LEN]})


def main():
    ap = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    ap.add_argument("--dry-run", action="store_true",
                    help="print what would be sent, send nothing, save no state")
    ap.add_argument("--first-run-hours", type=float, default=24,
                    help="with no saved state, forward posts from this many hours back")
    args = ap.parse_args()

    token = env("DISCORD_TOKEN")
    source = env("SOURCE_CHANNEL_ID")
    friend = env("FRIEND_USER_ID")
    state = Path(os.path.expanduser(env(
        "STATE_FILE", "~/.local/state/discord-forwarder/last_id")))

    dc = Discord(token)
    if state.exists():
        after = state.read_text().strip()
    else:
        since = datetime.now(timezone.utc) - timedelta(hours=args.first_run_hours)
        after = snowflake_from_time(since)

    msgs = new_messages(dc, source, after)
    if not msgs:
        print("Nothing new.")
        return

    if args.dry_run:
        for m in msgs:
            print("-" * 40)
            print(message_text(m))
            for a in m.get("attachments", []):
                print(f"[attachment] {a['filename']}")
        print(f"(dry run: {len(msgs)} message(s) would be sent)")
        return

    dm = dc.call("POST", "/users/@me/channels", json={"recipient_id": friend})
    state.parent.mkdir(parents=True, exist_ok=True)
    for m in msgs:
        forward(dc, dm["id"], m)
        state.write_text(m["id"])  # saved after each, so a crash never resends
        time.sleep(1.5)
    print(f"Forwarded {len(msgs)} message(s).")


if __name__ == "__main__":
    main()
