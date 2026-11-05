# Handoff: Gold Crafter 2.12.0 (based on 2.11.2)

## Changes
1. **After selling while waiting for gold, /orders is checked straight away.** See `checkOrdersNow` in `GoldCrafter.sellFinished` and in the `WAIT_FOR_GOLD` case. This runs with `fromWait = false`, so it collects without forcing a re-bid.
2. **"Wait for gold (sec)"** is `orderRecheckSeconds`, now 5-3600 s, editable in F10 and on the dashboard. For orders younger than 60 s (`REBID_MIN_MS`, per item, in `orderPlacedAt`):
   - empty orders are not cancelled;
   - wait-escalation re-bids are skipped.
3. **The DonutSMP scoreboard money line ("icon 637M") is read live.**
   - The line is learned by matching it to a fresh /bal: `Service.learnedMoneyLine`, saved in the `scoreboardMoneyKey` setting.
   - A periodic /bal checks it again.
   - Spending uses the low end of the shown range.
   - The display uses the exact /bal figure while it fits the range.
4. **Dashboard sale chime.** It uses Web Audio and plays when `sales.seq` goes up (AH sale seen in chat, or /sell).
5. **Dashboard parity with F10:**
   - fields: orderRecheckSeconds, orderCommand, verifyTicks, clickIntervalTicks;
   - toggles: humanClicks, remoteEnabled;
   - buttons: Clear pending (`clearPending` action), Copy remote, Copy LAN (`lanUrl` in status).

## Verification done
- `node tools/check-dashboard.cjs` passes.
- The javac syntax pass shows no syntax errors. Minecraft classes were unavailable, so there was no full compile.
- The scoreboard-line parser was tested on: "<icon> 637M", "1.3K", "3", "3d 13h" and a "§a$ 637M" line.

## Not done
- **The jar was not built.** The cloud session had no access to Mojang/Fabric downloads or to the `.build-cache`. Build on the PC with:
  `python build.py "C:\Users\Jinxed\Downloads\Auction_Helper_Basic_1.21.11_source\source\.build-cache"`
- **Not tested in game.**
