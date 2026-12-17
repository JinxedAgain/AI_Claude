#!/usr/bin/env python3
"""Forward new Zoom-link posts from private Discord channels to a friend's DMs.

Only posts with a zoom.us link are sent; everything else is skipped.

Runs once a day and exits (started by a systemd timer at a random time
between 9:20 and 9:30). It remembers the last message it forwarded from
each channel, so nothing is ever sent twice. If a channel has no new post
yet, it checks again every couple of minutes until one arrives or
WAIT_MINUTES runs out.
(It waits for a post with a Zoom link, not just any post.)

Uses YOUR account's token, because the source channel is private to you.
Discord's terms forbid automating user accounts; this is at your own risk.

Config comes from environment variables (see forwarder.env.example):
  DISCORD_TOKEN      your account token (keep it secret)
  SOURCE_CHANNEL_IDS the channels to read, comma-separated, in send order.
                     Add :Label to one to head its posts with that label,
                     e.g. 123:JDUN,456:GD/Brandon
  FRIEND_USER_ID     who to DM
  WAIT_MINUTES       optional (default 40); how long to wait for late posts
  STATE_DIR          optional; where the last forwarded IDs are kept
"""
import argparse
import json
import os
import random
import re
import sys
import time
from datetime import datetime, timedelta, timezone
from pathlib import Path

import requests

API = "https://discord.com/api/v10"
MAX_LEN = 2000
MAX_UPLOAD = 10 * 1024 * 1024  # non-Nitro upload limit
ZOOM_LINK = re.compile(r"https?://([\w-]+\.)*zoom\.us/", re.I)
ROLE_PING = re.compile(r"<@&\d+>")  # role pings show as junk in a DM


def has_zoom_link(m):
    text = [m.get("content", "")]
    for e in m.get("embeds", []):
        text += [e.get("url", ""), e.get("description", "")]
    return any(ZOOM_LINK.search(t or "") for t in text)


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


def message_text(m, channel_name="the daily channel"):
    name = m["author"].get("global_name") or m["author"]["username"]
    if channel_name.startswith("#") or channel_name.startswith("the "):
        parts = [f"**{name}** in {channel_name}:"]
    else:  # a label from the config, e.g. JDUN
        parts = [f"**{channel_name}**"]
    content = ROLE_PING.sub("", m.get("content", "")).strip()
    if content:
        parts.append(content)
    for e in m.get("embeds", []):
        if e.get("type") != "rich":  # link previews: Discord rebuilds those itself
            continue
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


def forward(dc, dm_id, m, channel_name):
    pieces = list(chunks(message_text(m, channel_name)))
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
                    help="print what would be sent, send nothing, save no state, don't wait")
    ap.add_argument("--test", action="store_true",
                    help="send the latest Zoom post from each channel now, even if already "
                         "sent; doesn't wait and doesn't change what the daily run remembers")
    ap.add_argument("--first-run-hours", type=float, default=24,
                    help="for a channel with no saved state, forward posts from this many hours back")
    args = ap.parse_args()

    token = env("DISCORD_TOKEN")
    sources, labels = [], {}
    for entry in env("SOURCE_CHANNEL_IDS").split(","):
        cid, _, label = entry.strip().partition(":")
        if cid.strip():
            sources.append(cid.strip())
            labels[cid.strip()] = label.strip()
    friend = env("FRIEND_USER_ID")
    wait = float(env("WAIT_MINUTES", "40"))
    state_dir = Path(os.path.expanduser(env(
        "STATE_DIR", "~/.local/state/discord-forwarder")))

    dc = Discord(token)
    names = {}
    for c in sources:
        ch = dc.call("GET", f"/channels/{c}")
        names[c] = f"#{ch['name']}" if ch.get("name") else "the channel"
        if labels[c]:
            names[c] = labels[c]

    def last_id(c):
        f = state_dir / c
        if f.exists():
            return f.read_text().strip()
        since = datetime.now(timezone.utc) - timedelta(hours=args.first_run_hours)
        return snowflake_from_time(since)

    if args.dry_run:
        total = 0
        for c in sources:
            for m in new_messages(dc, c, last_id(c)):
                if not has_zoom_link(m):
                    continue
                total += 1
                print("-" * 40)
                print(message_text(m, names[c]))
                for a in m.get("attachments", []):
                    print(f"[attachment] {a['filename']}")
        print(f"(dry run: {total} message(s) would be sent)")
        return

    if args.test:
        dm = dc.call("POST", "/users/@me/channels", json={"recipient_id": friend})
        sent = 0
        for c in sources:
            recent = dc.call("GET", f"/channels/{c}/messages", params={"limit": 50})
            zoom = [m for m in recent if has_zoom_link(m)]
            if not zoom:
                print(f"No Zoom post in the last 50 messages of {names[c]}.")
                continue
            latest = max(zoom, key=lambda m: int(m["id"]))
            forward(dc, dm["id"], latest, names[c])
            sent += 1
            time.sleep(random.uniform(1.5, 4))
        print(f"Test: sent {sent} message(s).")
        return

    dm = None
    state_dir.mkdir(parents=True, exist_ok=True)
    pending = list(sources)          # channels still waiting for today's post
    deadline = time.monotonic() + wait * 60
    sent = 0
    while True:
        for c in list(pending):
            got_zoom = False
            for m in new_messages(dc, c, last_id(c)):
                if has_zoom_link(m):
                    if dm is None:
                        dm = dc.call("POST", "/users/@me/channels",
                                     json={"recipient_id": friend})
                    forward(dc, dm["id"], m, names[c])
                    sent += 1
                    got_zoom = True
                    time.sleep(random.uniform(1.5, 4))
                (state_dir / c).write_text(m["id"])  # saved after each: no resends
            if got_zoom:
                pending.remove(c)
        if not pending or time.monotonic() >= deadline:
            break
        time.sleep(random.uniform(90, 150))

    print(f"Forwarded {sent} message(s).")
    for c in pending:
        print(f"No new Zoom link in {names[c]} within {wait:g} minutes; "
              "it will go out on the next run.")


if __name__ == "__main__":
    main()
