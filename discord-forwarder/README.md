# Discord daily forwarder

Copies new posts from one private Discord channel to a friend's DMs,
using your own account. It runs a few times each morning, sends only what
it hasn't sent before, and then exits. Nothing stays logged in.

> **Risk:** Discord's terms forbid automating a user account, and accounts
> can be banned for it. This keeps the footprint small (a few API calls a
> day), but the risk isn't zero. Your token gives full access to your
> account: never share it or commit it.

## 1. Get the three values

- **Channel and friend IDs:** in Discord, go to Settings → Advanced and turn
  on Developer Mode. Then right-click the channel and choose Copy Channel ID,
  and right-click your friend and choose Copy User ID.
- **Your token:** open Discord in a desktop browser, press F12, and go to the
  Network tab. Click around in Discord, open any request to `discord.com/api`,
  and copy the value of its `Authorization` request header. Changing your
  password invalidates it, so if the script reports a 401, get a new one.

You and your friend must be able to DM each other, for example by being
friends on Discord.

## 2. Install on the Ubuntu server

```bash
sudo apt install -y python3-requests
mkdir -p ~/discord-forwarder ~/.config/systemd/user
cp forward.py ~/discord-forwarder/
cp forwarder.env.example ~/.config/discord-forwarder.env
chmod 600 ~/.config/discord-forwarder.env
nano ~/.config/discord-forwarder.env        # fill in the three values
```

## 3. Test it without sending anything

```bash
set -a; . ~/.config/discord-forwarder.env; set +a
python3 ~/discord-forwarder/forward.py --dry-run
```

This prints the last 24 hours of posts it would forward.

## 4. Schedule it

```bash
cp discord-forwarder.service discord-forwarder.timer ~/.config/systemd/user/
systemctl --user daemon-reload
systemctl --user enable --now discord-forwarder.timer
sudo loginctl enable-linger "$USER"     # keep running when you're logged out
```

The timer runs at 9:20, 9:40, 10:00 and 10:30 (server time, with up to
two minutes of jitter). To change the times, edit the `OnCalendar` lines.
Check the server's timezone with `timedatectl`.

Useful commands:

```bash
systemctl --user list-timers discord-forwarder.timer   # next run
systemctl --user start discord-forwarder.service       # run now
journalctl --user -u discord-forwarder -n 50           # logs
```

The first real run forwards the last 24 hours of posts. After that it
forwards only new ones. To start fresh, delete
`~/.local/state/discord-forwarder/last_id`.
