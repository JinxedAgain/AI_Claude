# Discord daily forwarder

Copies the daily posts from two private Discord channels to a friend's
DMs, using your own account. It runs once a day, at a different random time
between 9:20 and 9:30. It sends only what it hasn't sent before, then exits,
so nothing stays logged in between runs. If a channel's post isn't up yet,
it checks again every couple of minutes, for up to 40 minutes.

> **Risk:** Discord's terms forbid automating a user account, and accounts
> can be banned for it. This keeps the footprint small (a few API calls a
> day), but the risk isn't zero. Your token gives full access to your
> account: never share it or commit it.

## 1. Get the values

- **Channel IDs:** already filled in `forwarder.env.example`. Posts are sent
  in the order the channels are listed there.
- **Friend's ID:** in Discord, go to Settings → Advanced and turn on Developer
  Mode. Then right-click your friend and choose Copy User ID.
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
nano ~/.config/discord-forwarder.env        # add your token and friend's ID
```

## 3. Test it without sending anything

```bash
set -a; . ~/.config/discord-forwarder.env; set +a
python3 ~/discord-forwarder/forward.py --dry-run
```

This prints the Zoom posts from the last 24 hours that it would forward.

To really send a test to your friend now (the latest Zoom post from each
channel, even if already sent; the daily run is unaffected):

```bash
set -a; . ~/.config/discord-forwarder.env; set +a
python3 ~/discord-forwarder/forward.py --test
```

## 4. Schedule it

These steps assume you're logged in as root, with the files in `/root`.
(`systemctl --user` doesn't work for root, so these are system-wide units.)

```bash
cp discord-forwarder.service discord-forwarder.timer /etc/systemd/system/
systemctl daemon-reload
systemctl enable --now discord-forwarder.timer
```

Useful commands:

```bash
systemctl list-timers discord-forwarder.timer   # next run
systemctl start discord-forwarder.service       # run now
journalctl -u discord-forwarder -n 50           # logs
```

Only posts with a zoom.us link are forwarded; the rest are skipped.

The timer fires Monday to Friday at 9:20 plus a random 0 to 10 minutes. systemd
picks a new random time every day. The window uses the server's timezone:
check it with `timedatectl`, and if needed set yours, for example
`sudo timedatectl set-timezone America/New_York`. To change the window, edit
`OnCalendar` (the start) and `RandomizedDelaySec` (its length) in the timer.
If the server was off at that time, the run happens when it next boots.

Useful commands:

```bash
systemctl --user list-timers discord-forwarder.timer   # next run
systemctl --user start discord-forwarder.service       # run now
journalctl --user -u discord-forwarder -n 50           # logs
```

The first real run forwards the last 24 hours of posts from each channel.
After that it forwards only new ones. To start fresh, delete the files in
`~/.local/state/discord-forwarder/`.
