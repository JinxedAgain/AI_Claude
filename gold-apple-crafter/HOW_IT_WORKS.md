# Gold Apple Crafter 2.12.0: how it works

A client-side Fabric mod for Minecraft **1.21.11**, built for DonutSMP. It turns gold into golden apples (or any other crafting-table item) a full stack at a time. It restocks from your `/orders`, places competitive buy orders for gold and apples, and sells each stack wherever it pays more: the auction house (`/ah`) or the server shop (`/sell`). A panel on the right of the screen and a web "Control Room" you can open from your phone show what it's doing and what it's earning.

Everything happens through the same menus, chat commands and clicks a player would use. Nothing is changed on the server.

## What's new in 2.12.0

- **After selling, orders are checked straight away.** When the mod finishes selling while it waits for gold, it opens /orders right away and collects anything delivered. Before, it waited out the rest of the timer. If nothing is there, it checks prices as usual and then goes back to waiting.
- **"Wait for gold (sec)"** (F10 and the dashboard, 5-3600 s, default 60): how long to wait between order checks while waiting for deliveries. It is the same config key as before (`orderRecheckSeconds`), but the minimum is now 5 s.
  - To stop short waits from churning orders, an order placed less than **60 s** ago is never cancelled for being empty or re-bid above itself.
- **Live balance from the DonutSMP scoreboard.** The sidebar money line is just an icon and an amount ("637M"), so it is found by matching it against your first `/bal`, then remembered (`scoreboardMoneyKey`).
  - From then on the balance updates live.
  - A `/bal` is still read every "Re-check /bal" seconds. If it no longer matches, the line is found again.
  - The display keeps the exact `/bal` figure while it still fits the rounded number shown.
  - Spending decisions use the **low end** of what the scoreboard shows ("637M" = $637,000,000).
- **Sale sound on the dashboard.** A coin chime plays every time one of your AH listings is bought or a /sell goes through. Use **Sale sound ON/OFF** (remembered per browser) and **Test sound**. Phones and browsers only allow sound after you tap the page once.
- **Every F10 control is now on the dashboard as well:**
  - Wait for gold, Order search, Ticks to confirm a click, Ticks between clicks.
  - The Mouse and Web toggles.
  - Clear pending, Copy remote and Copy LAN.


---

## 1. The files

| File | What it does |
|---|---|
| `GoldCrafter.java` | The core: keys, the main state machine, crafting, restocking from /orders, buy orders, selling on /ah and /sell. |
| `Product.java` | What is being made. Reads recipes from your recipe book (crafting-table recipes only), works out the ingredients and their compressed forms (block → ingot → nugget), and counts what you hold. |
| `Settings.java` | `config/goldcrafter.json`, money parsing ("52.4k", "3.7m"), reading prices the server shortens ("$53K"), the margin maths, and the Review Order check. |
| `Service.java` | Session stats, earnings windows and estimates, net worth, `/bal` reading, auto-rejoin/resume, and the actions the dashboard can trigger. |
| `HudPanel.java` | Collects the numbers for the on-screen panel and draws it. |
| `HudLayout.java` | The panel's layout and formatting. It has no Minecraft types, so the same layout can be rendered outside the game for a preview. |
| `RemoteServer.java` | The token-protected web server for the dashboard, the game-screen capture, and remote clicks, keys and commands. |
| `GoldConfigScreen.java` | The F10 settings screen and its live margin calculator. |
| `Planner.java`, `PlannerScreen.java` | The F4 item planner: prices and margins for any craftable item before anything is bought. |
| `assets/goldcrafter/web/index.html` | The dashboard page, served by the mod itself. |

---

## 2. Keys and screens

| Key | Where | What |
|---|---|---|
| **F7** | inside a crafting table, while looking at it | Start. Press again (or Esc) to stop. If you weren't looking at the table, only crafting runs (no restock, orders or selling). |
| **F10** | anywhere | Settings and the margin calculator. Opening it stops a run. |
| **F4** | anywhere, while stopped | Item planner. |
| **F6** | in any menu | Writes that menu's slots, items and tooltips to `config/goldcrafter-menu-dump.txt`, for debugging a new menu. |

Clicking inside a menu yourself stops the bot straight away, so you can always take over.

---

## 3. The engine

### The state machine
The mod runs once per game tick (20 per second). A single `mode` says what it is doing: crafting, collecting from /orders, reading prices, ordering, listing, using /sell or waiting. Every step does one small thing and moves to the next mode. Every mode that waits for a menu has a 12-second timeout. When something unexpected happens, the mod stops and says why instead of clicking anyway.

### Reading menus safely
Servers fill menus a moment after they open. A menu is only read after its contents have stayed exactly the same for **8 ticks** (0.4 s), and its title must match the menu expected ("Orders -> Your Orders", "Sell", and so on). That is why the mod never clicks a half-loaded page.

### Human-style clicking (the "Mouse" toggle, on by default)
Clicks in the crafting table work like a person's:
1. The real mouse cursor glides to the slot in a few steps.
2. It clicks.
3. The mod waits until the menu has stopped changing for "Ticks to confirm a click" (default 4).
4. It checks that the click really worked: the item is on the cursor, the slot is filled, or the grid is filled.

If the server undid a click (anti-cheat), the mod clears its plan, looks at the table again and redoes it. After 5 undone clicks in a row it stops and suggests raising "Ticks between clicks".

---

## 4. Crafting

**Golden apples (the "classic" engine).** The mod only crafts **full batches**: 8 stacks of ingots plus a stack of apples gives 64 golden apples per craft.
1. Leftovers in the grid go back to the inventory.
2. With fewer than 512 ingots, it puts a stack of gold blocks in the grid and shift-clicks the result to make ingots. It checks first that there's room for them.
3. It fills the 8 outer slots with 64 ingots each and the centre with 64 apples, then shift-clicks the result.
4. With fewer than 64 apples, or not enough gold, it never crafts a partial batch. It goes to restock instead.
5. If there's no room for the output, it sells first.

**Any other item.** The recipe book's "craft all" fills the grid, so the server does the placing, and the result is shift-clicked out. If an ingredient is short but you hold a compressed form (Block of Gold → Gold Ingot → Gold Nugget), it unpacks one step with the recipe book.

**Your inventory comes first.** The mod checks what you already hold, counting gold blocks as 9 ingots, before it collects or orders anything. If you can craft, it crafts.

---

## 5. Restocking from /orders

When an ingredient runs out:
1. The free inventory slots, minus 11 kept spare for ingots and output, are shared between the bought items (Block of Gold, Apple) in proportion to what one craft uses.
2. `/orders` → the chest in the bottom row (**Your Orders**) → your order for the item → **Edit Order** → the chest → **Collect Items**. Each stack is shift-clicked into your inventory until the target is met or you're out of room.
3. "You have no items to collect", or an empty Collect screen that stays empty for **2.5 s**, means nothing came out of that order.
4. **Empty orders are cancelled before moving on.** If nothing at all came out of an order on this visit, the mod cancels it (Edit Order → Cancel → Confirm) and then looks at your next order. The money comes back to /bal, and after collecting, the order round places one fresh order at the top.
   - If the empty Collect screen opened, it goes back to that order's Edit Order page to cancel it. Before cancelling, it checks the order's "Delivered" count hasn't gone up in the meantime; if it has, it collects instead.
   - It checks the cancelled order really disappeared. If it didn't, it steps past it instead of trying again.
   - Orders it took items from are never cancelled. Neither are orders with no Cancel button (completed ones).
   - Empty orders are only cancelled when the mod will replace them: "Order" is on, and for apples "Order others" too. At most 6 are cancelled per restock.
5. It never clicks Steal or Store; those buttons belong to another mod.

The "Delivered" counts in your order tooltips ("177/1.9K Delivered") are remembered. If they have gone up when it next checks, items are waiting, so it collects them before re-bidding.

---

## 6. Buying: competitive buy orders

### One round covers every short ingredient
After restocking, if you still can't craft, the mod builds an **order round**: Block of Gold first if gold is short, then Apple (and any other ingredient) if that's short too. Each item goes through the same steps:

1. **Fresh `/bal`.** Only money above your minimum (default **$50M**) may go into an order.
2. **Golden apple price.** `/ah golden_apple stack` reads the cheapest stack on the AH. That sets the market sell price used for the margin. It is skipped for the second item of a round.
3. **Top order.** `/order gold block` or `/order apple` lists orders for every matching item. For "apple", the first pages are usually Enchanted Golden Apples and Golden Apples. The mod clicks the **next-page arrow** (bottom-right corner, never an order) until a page shows real Apples, up to 30 pages. It then reads the highest Apple price on that page from the order tooltips. "Golden Apple" never counts as "Apple".
4. **Your Orders.** The mod reads your own orders for the item: the price, whether each one is active or completed, and how many were delivered.
5. **Decide**, as described below.
6. **New Order** dialog:
   1. Choose Item: search, then pick the exact item.
   2. How many: type the amount, press Next.
   3. Price per item: checks the amount shown, types the bid, presses Review Order.
   4. Review Order: checks the item, amount, price and total against what was meant, and the max total.
   5. Writes a "pending" note and presses Create Order. The note is cleared once the dialog closes.

### The bid
- `bid = (top price + outbid), rounded up`.
  - **Gold:** outbid by "Outbid top order by" (default $500), in $100 steps.
  - **Apples and other ingredients:** outbid by "Outbid other ingredients by" (default **$10**), in **$1** steps. Before 2.8.0, apples used gold's $500 outbid and $100 rounding, which made apple bids jump far too high.
- The server shortens prices. "$53K" can mean anything from $53,000 to $53,099, so the mod bids against the **top of that range**.
- **Nobody else is buying that item:** the mod opens the market at your last price for it (apples: at least your apple price).

### When it doesn't bid
- **Your order is already the top one:** done.
- **The bid would break your margin:** with "Capped" on, it places the order at the highest price that still keeps the margin; it may not be top, so it may fill slower. With "Capped" off, it doesn't bid.
- **Your order costs more than the margin now allows** (for example, the AH filled up and /sell pays less): the order is replaced at a lower price.

### Re-bidding
- If a whole wait (60 s by default) passes with nothing delivered for that item, the mod cancels the empty order and places a new one just above it.
- When chat says one of your orders was **outbid**, it re-checks straight away instead of waiting.

### Cancelling safely
Before outbidding, your old order is cancelled, but **only if it's empty**:
- **Edit Order:** the mod clicks the collect chest once. "You have no items to collect" means the order is empty.
- **If items are waiting,** it collects them next check instead of cancelling.
- **To cancel:** Cancel → Confirm, then it checks that the order really disappeared from Your Orders before placing the new one.
- **Limit:** at most 10 cancels per round, then it stops to be safe.

### Order sizes
- **Gold:** "Max total per order" ÷ bid (default $100M per order).
- **Apples and others:** "Order amount: other ingredients" (default 1,728 = 27 stacks).
- **Your balance always wins.** The amount is cut to what your balance allows above your minimum. If that's less than 64 items, nothing is ordered.

---

## 7. The margin maths (same as your spreadsheet)

```
sell per apple     = golden apple stack price ÷ 64
cost per apple     = gold block price × 8/9  +  apple price
margin             = (sell − cost) ÷ sell
max gold price     = (sell × (1 − margin%) − apple price) ÷ (8/9)
```

Example: a stack sells for $3.2M (so $50,000 per apple), apples cost $900 and gold costs $53,000.
- Cost per apple = 53,000 × 8/9 + 900 = **$48,011**.
- Margin = **4.0%**.
- To keep a 10% margin, gold must be at most (50,000 × 0.9 − 900) ÷ 8/9 = **$49,612**.

**Which margin is enforced**
- **"Margin" on:** your Min margin %, but never below **5%**.
- **"Margin" off:** 5%.
- **The mod never buys below a 5% margin, whatever the settings say.**

**Cost basis.** "Your gold cost" is the average price of every gold order you've placed (else your last bid, else your max). The apple price updates to your latest apple bid.

**AH full.** For 30 minutes after the AH turns you away, the sell price used for bids is the lower of the AH price and what /sell pays, because /sell is the realistic way out.

---

## 8. Selling: whichever pays more

Selling starts when the inventory is too full to keep crafting or restocking. It also runs while the mod is waiting for deliveries, so the wait isn't wasted.

### Choosing the channel (new in 2.8.0)
1. With Smart $ on, `/ah golden_apple stack` reads the cheapest competing stack. The AH listing price would be **just under it (by "Undercut by", default $1,000), never below your margin floor**. If the cheapest listing is your own, it matches it.
2. **The /sell price is unknown or older than 30 minutes:** the mod opens `/sell`, puts **one** stack in, and reads what the shop pays from its tooltip.
3. **The remembered /sell price already looks at least as good as the AH:** it opens /sell and re-reads the live price there.
4. **In the Sell chest, the final call is made with the live price:**
   - **/sell pays at least as much as the AH listing, and keeps your margin:** the rest of the stacks go in and the green pane is clicked. You're paid instantly and no listing slot is used.
   - **The AH pays more, or /sell is below your margin:** the stack is taken back out, the chest is closed only once it's empty, and the apples are listed on the AH.
5. Otherwise it goes straight to the AH.

### Listing on the AH
1. `/ah` → **Your Items**. The gray glass panes are free listing slots; up to 20 pages are checked. Your own listings and their prices are read too (for smart pricing and net worth).
2. **No free slots,** or chat says "You have too many listed items": it falls back to `/sell`, and only if /sell keeps your margin. Otherwise it holds the apples and tries again later.
3. **Hotbar (new in 2.8.0).** The mod opens your inventory **once** and moves full stacks into **every empty hotbar slot**. It then scrolls through the hotbar, selecting each stack and selling it, and only opens the inventory again when the hotbar runs out. If no hotbar slot is empty, it swaps one stack onto a slot that isn't holding a tool or weapon. If the server keeps undoing the moves, it stops after 4 tries.
4. Each listing:
   1. Types `/ah sell <price>`.
   2. Checks the dialog says "Are you sure you want to sell this?" and that you're still holding a full stack.
   3. Presses **Yes**.
   4. Waits for "You listed …" (or the stack leaving your inventory).

### The /sell shop
- If the Sell chest isn't empty when it opens, everything is handed back and nothing is sold.
- Only the product may be in the chest.
- The price comes from the item tooltip. When unsure, the lowest reading is used.
- Everything is taken back out before closing whenever it decides not to sell, because closing can sell what's inside.

---

## 9. Earnings, estimates and net worth (new in 2.8.0)

**Estimated profit.** The "made" count is:
- golden apples gained in your inventory,
- plus stacks listed,
- plus items sold with /sell,
- plus earlier runs.

Every time that count goes up, the gain is stamped with the time and its profit at that moment. **Profit per item = best sell price − what one costs to make.** The best sell price is the higher of the AH market price and /sell, or /sell only while the AH is full. Items that briefly leave the inventory (into the Sell chest and back) are never counted twice.

**Last 1m / 2m / 5m / 10m / 30m / 1h.** The estimated profit of everything made in that window.

**Estimate 1h / 6h / 24h.** The profit made in the **last 15 minutes**, scaled to an hour, then ×6 and ×24. While the session is younger than 15 minutes, the whole session is used.

**Balance Start / Now / Net.** Your first `/bal` reading of the session, the latest one, and the difference.

When `/bal` is read:
- 8 seconds after you join,
- when a run starts,
- every 2 minutes after that, running or not (`balanceCheckSeconds`, also on the dashboard),
- 3 seconds after money moves (an order placed or cancelled, a /sell sale, an AH sale seen in chat),
- right before every order.

A reply it can't read is retried after 20 s, 40 s and so on (up to 5 minutes), and the log shows what the server said. That way an unusual reply format can be added.

How the reply is read:
- It must come within 10 seconds of the mod's own `/bal`.
- It must start with balance wording ("You have $…", "Your balance is $…", "Balance: $…", or just "$…"). Small-caps text counts.
- Player chat never counts, because it starts with a name.
- Lines about money moving (bought, sold, paid, received…) never count either.

No automatic `/bal` is sent in the middle of an order round; the round reads its own. Refunds from cancels are only added on top of a reading that was asked for before the cancel. Between readings, "Now" is adjusted for money the mod moved: orders placed or cancelled, /sell income, and AH sales seen in chat. Those adjustments are for display only. **Spending decisions always use a fresh /bal.**

**Net worth** = balance + money still reserved in your active buy orders + your AH listings at their list prices + inventory value.
- **Orders:** price × items not yet delivered, from the order tooltips, as last read in Your Orders.
- **AH listings:** as last read in Your Items, plus listings made since.
- **Inventory:** golden apples at the best sell price, gold at your cost basis, apples at your apple price.

It doesn't include items delivered to an order but not yet collected (the tooltips don't show how many are left), or anything outside your inventory.

**Session timer.** The time since the game started, or since you pressed "Reset session" on the dashboard. "Run" is the time since the current run started.

---

## 10. The HUD panel

From top to bottom:
1. **Header:** session timer, what the mod is doing right now, and the run timer.
2. **Profit (est.):** the big number, the average per hour over the last 15 minutes, and balance Start / Now / Net.
3. **Last:** estimated profit for 1m, 2m, 5m, 10m, 30m and 1h.
4. **Estimate:** 1h, 6h and 24h at the current pace, plus items made per hour and profit per item.
5. **Net worth:** the total, with balance, orders (and how many), AH (and how many stacks) and inventory.
6. **Market:**
   - top order and your last bid for gold and apples,
   - your max gold bid and cost per apple,
   - AH and /sell margins, with an arrow to the better channel,
   - per-stack prices.
7. **Inventory:** every form of each ingredient, golden apples, and free slots.
8. **Footer:** the latest message (or the countdown to the next order check), plus made / listed / orders counters.

The panel shrinks itself when the window is small or the GUI scale is big. "HUD size" in F10 or the dashboard (0.5 to 1.5) sets its normal size.

---

## 11. The Control Room (web dashboard)

- **Where it runs.** The mod runs a small web server on port **8765**. Every request needs your secret token. A wrong token gets a 0.75 s delay, to slow down guessing.
- **Getting there.** F10 → **Copy link** gives you a link for your GitHub launcher page, which remembers the address and token. **Copy direct** gives you the plain link.
- **Reaching it from anywhere.** Use **Tailscale**. Never port-forward this port.
- **Keep the token private.** If it leaks, delete `remoteToken` from the config and restart; a new one is made.

What the page shows and does:
- **Status bar:** player, server, what it's doing, the session and run timers, and Start / Stop.
- **Cards:**
  - estimated profit and average per hour (last 15 min),
  - estimates for 1h / 6h / 24h,
  - net worth,
  - balance with net since the start,
  - items made.
- **Game screen:** a picture of your game, refreshed every second, captured only while the page is open.
  - **Tap the picture to click there.**
  - Use the **Left click / Right click / Shift click** buttons for the other kinds of click (new in 2.8.0, for iPhone, where long-press doesn't work). Tapping Right click or Shift click makes only the **next** tap that kind of click. Tick **keep** to make every tap that kind.
  - A ring shows where each tap landed. On a computer, right-clicking the picture still right-clicks.
  - There are Esc, Enter, Inventory and F7 buttons, and a box for chat or `/commands`.
  - Any remote click or key stops the bot first.
- **Earnings table:** profit, items made and the hourly pace for each window, plus this session's AH and /sell sales. **Reset session** is here too.
- **Market:** top orders and your bids per item, which item is being ordered right now, the max bid, margins and the best channel, per-stack prices (with how old the /sell price is), inventory, and buttons for Check prices, Check balance and Rejoin now.
- **Net worth:** each part, with how long ago it was read.
- **All-time:** this session, last session and all time side by side:
  - estimated profit,
  - items made,
  - how long the bot actually ran,
  - **average pace** (profit ÷ hours the bot was running: a real average, not the 15-minute estimate),
  - **best hour** (the most profit in any 60 minutes, with when).
  
  It also shows your **net worth all-time high**. Saved in `config/goldcrafter-stats.json`. "Last session" is your previous game launch (or the session before your last "Reset session").
- **Price history:** line charts of:
  - the AH and /sell margins (with your minimum margin as a dashed line),
  - the golden apple stack price on /ah and /sell,
  - the top Block of Gold and Apple orders.
  
  A point is added only when the bot actually reads a price while it works; nothing extra is checked for the charts. Pick 6h / 24h / 7d / All. Hover or tap a chart to see the values at that time. Each chart has a Table view. Saved in `config/goldcrafter-history.json` (up to 2,000 readings per line).
- **Item planner, Controls** (every toggle and price setting) and **Activity** (the last 40 messages).

---

## 12. Service features

- **Maintenance.** When chat says something is under maintenance (for example "This chunk is under maintenance"):
  1. The mod stops the run and disconnects you.
  2. It waits **5 minutes** ("Maintenance wait (min)" on the dashboard).
  3. It reconnects, and resumes if a run was going.

  If you're *kicked* with a maintenance reason, it waits the same 5 minutes before rejoining instead of 15 seconds. If the message is still there after reconnecting, it disconnects again and waits another 5 minutes. Players typing "maintenance" in chat don't count: lines that start with a player name are ignored. While it waits, the dashboard shows a countdown, and **Stop** cancels the reconnect. Turn it off with the "Maintenance disconnect" toggle.
- **Auto-rejoin.** Only after a kick or lost connection (the "Disconnected" screen), never when you quit yourself. It waits 15 s, then doubles the wait each failed try, up to 16×.
- **Auto-resume.** 15 s after rejoining, the mod opens the crafting table it remembers and starts again. You need to be within reach of it.
- **Item planner (F4 / dashboard).** Type an item id, for example `golden_carrot`.
  1. The mod reads the recipe from your recipe book. Crafting-table recipes only: no furnaces or smithing.
  2. It checks the top `/order` price of every form of every ingredient and the cheapest `/ah` listing of the item.
  3. It reports the cheapest way to buy each ingredient, the cost per item, the AH margin, and the highest bid that keeps your margin.
  4. **Use this item** makes it the product. Each product keeps its own settings.
  5. **Back to golden apples** returns to the classic setup.

---

## 13. Settings (`config/goldcrafter.json`, F10, dashboard)

Money fields accept `52400`, `52,400`, `52.4k`, `3.7m` and `1b`.

**Buying**

| Setting | Default | Meaning |
|---|---|---|
| `autoOrder` ("Order") | on | Place buy orders at all. |
| `maxGoldPrice` | 50k | Never bid more than this per gold block. |
| `outbidBy` | 500 | How far above the top gold order to bid (max 50k). |
| `maxOrderTotal` | 100m | Biggest single gold order. |
| `minBalance` | 50m | Orders never take /bal below this. |
| `orderRecheckSeconds` ("Wait for gold") | 60 | Seconds between order checks while waiting for deliveries (5-3600). |
| `orderCommand` | order gold block | The command used to look up gold orders. |
| `autoOrderOthers` ("Order others") | on | Also buy apples and other ingredients. |
| `maxOtherPrice` | 2000 | Max price per apple or other ingredient. |
| `otherOutbidBy` | 10 | Outbid step for apples and other ingredients. |
| `otherOrderAmount` | 1728 | How many apples or others per order. |
| `capOrders` ("Capped") | on | Bid the most that keeps the margin instead of skipping. |

**Margin**

| Setting | Default | Meaning |
|---|---|---|
| `marginCap` ("Margin") | on | Enforce your min margin (never below 5%). |
| `minMarginPercent` | 10 | Your minimum margin. |
| `applePrice` | 550 | What an apple costs you. It updates to your latest apple bid. |
| `goldenStackPrice` | 3.7m | Market price of a stack. It updates from /ah when "Read AH" is on. |
| `readAhPrice` ("Read AH") | on | Read the golden apple stack price before ordering. |

**Selling**

| Setting | Default | Meaning |
|---|---|---|
| `autoSell` ("Sell") | on | Sell when full and while waiting. |
| `smartPricing` ("Smart $") | on | Undercut the cheapest AH listing (never below your margin). |
| `undercutBy` | 1000 | How far under the cheapest listing, per stack. |
| `sellPrice` | 3.799m | Fixed AH price when Smart $ is off. |

**Clicking**

| Setting | Default | Meaning |
|---|---|---|
| `humanClicks` ("Mouse") | on | Move the mouse and verify every crafting click. |
| `verifyTicks` | 4 | Ticks a menu must stay unchanged before a click counts as done. |
| `clickIntervalTicks` | 1 | Ticks between clicks. |

**Service**

| Setting | Default | Meaning |
|---|---|---|
| `hudEnabled` ("HUD") | on | Show the panel. |
| `hudScale` | 1.0 | Panel size, 0.5 to 1.5. |
| `autoRejoin` / `rejoinDelaySeconds` | on / 15 | Rejoin after a kick or lost connection. |
| `autoResume` | on | Start again after rejoining. |
| `balanceCheckSeconds` | 120 | Re-read /bal this often (30 to 3600 s). Configs still on the old 300 s default are moved to 120 s. |

**Dashboard**

| Setting | Default | Meaning |
|---|---|---|
| `remoteEnabled` ("Web") | on | The dashboard. Restart Minecraft after changing it. |
| `remotePort` / `remoteBind` | 8765 / 0.0.0.0 | Where it listens. |
| `remoteToken` | random | The secret in your link. |
| `screenShare` | on | Allow the live game picture. |

**Written by the mod**

These are bookkeeping, not settings: `orderSpent`, `lastOrderPrice`, `goldPaidTotal`/`goldPaidCount` (your gold cost basis), `lastShopPayEach`/`lastShopReadAt` (the last /sell price and when it was read), `lastOtherPrices`, `pendingOrder`, `profiles` (per-product settings), and the remembered crafting table.

---

## 14. Safety rules: what the mod never does

- It never spends /bal below your minimum ($50M). Every order round starts with a fresh `/bal`.
- It never buys below a 5% margin, whatever the settings.
- It never creates an order unless the Review Order screen shows exactly the item, amount, price and total it meant, within your max total.
- If an order's outcome is unknown (the game closed mid-order), it won't order again until you check /orders and clear the note in F10.
- It never cancels an order that still holds items. It checks a cancelled order is really gone before bidding again, and stops after 10 cancels in one round.
- It never clicks Steal or Store, or an order on the public orders page (that would deliver items to someone else's order).
- It never sells on /sell below your margin, and never closes the Sell chest with items it decided not to sell.
- It stops instead of guessing whenever a menu, dialog or confirmation isn't what it expected.

---

## 15. Building from source

See `BUILD.txt`. In short:
1. Compile `src/main/java` against the Minecraft 1.21.11 named jars (Java 21, `-encoding UTF-8`).
2. Zip the classes and resources.
3. Remap from yarn "named" to "intermediary" with tiny-remapper, so the jar runs on Fabric.

---

## 16. What's new in 2.11.0

- **Cancelled orders:** "Order Canceled" orders count as finished. They're still collected from (they only stay while they hold items), but they no longer count as your active or top order, hold no reserved money, and are never cancelled again.
- **Real costs:** the "Delivered" count on each order only goes up, so every rise is items bought at that order's price. Gold and apple costs are now the average price of what was actually delivered, weighted toward recent deliveries. Before, gold cost was the average of whole orders placed, even ones cancelled half-filled. Margins, max bids and profit use the delivered cost.
- **Never list on the AH below your margin:** every listing is checked at its real price (including the fixed price and the fallback when the AH price couldn't be read). If it's below your margin floor, the mod holds the apples and tries again later. If the inventory is full, crafting waits.
- **AH price:** the cheapest listing on the page is used everywhere (before, the order step used the first listing).
- **Balance from the scoreboard:** when the sidebar shows your money, orders use it directly and no `/bal` is sent. `/bal` is only used if no money line is found.
- **`build.py` and `CLAUDE.md`** for building and for future sessions.

## What was new in 2.10.0

- **Live balance from the scoreboard:** if the server's sidebar shows a money line ("Money: $189.17M"), that's used as your balance on the HUD and website, updated every tick. Spending decisions still use a fresh `/bal`.
- **Net worth = real money:** balance + money still reserved in your buy orders. Unsold AH listings and inventory are shown separately as "unsold (est.)", because you don't have that money until they sell. The all-time high now follows the real-money number.
- **Refresh net worth (website):** while stopped, reads `/bal`, Your Orders and your AH listings in one go, so all three update together.
- **Money animation (website):** when you earn money (a /sell sale, or an AH sale), a "+$3.29M" card pops up with a glow around Balance and Net worth. With a scoreboard balance it waits until the money is really in your balance. Refunds from cancelled orders don't count as earnings.
- **No extra /bal after AH sales.**
- **HUD fits around the scoreboard:** smaller by default (0.85). When the server shows a sidebar scoreboard, the stats sit above it and the market/inventory part sits below it. On small screens the whole panel moves to the left of the scoreboard.
- **Quiet chat:** Gold Crafter messages now go to the action bar and the log instead of chat. Stops and errors still go to chat. Turn on "Chat debug messages" on the website to get everything in chat again.
- **Tailscale:** F10 shows the Tailscale address (100.x). The website warns you when you opened it with your home address and links the Tailscale one.
- **Right click in the world (website):** with no menu open, Right click uses whatever you're looking at, such as the crafting table. Left click in the world does nothing. **Open table** opens the remembered crafting table without starting.

## What was new in 2.9.0

- **Maintenance:** a maintenance message in chat disconnects you, waits 5 minutes, reconnects and resumes.
- **Price history charts on the website:** AH and /sell margins, golden apple, gold block and apple prices, recorded whenever the bot checks them.
- **All-time stats on the website:** this session, last session and all time, with the real average pace, best hour and net worth all-time high.
- **More room around the 1h / 6h / 24h estimate** on the website; it stacks into rows when the card is narrow.

## What was new in 2.8.2

- **/bal is read reliably:** 8 s after joining, at the start of every run, every 2 minutes, and right after money moves. Missed replies are retried and logged.
- **The reply reader is more forgiving:** prefixes like "[Money]", small-caps text and "Your balance is" all work. Player chat still never counts.
- **Net worth and balance show what's happening** ("checking /bal...") instead of a blank.

## What was new in 2.8.1

- **Empty orders are cancelled while collecting:** an order with nothing to collect is cancelled before the mod moves on to your next order. Afterwards one fresh top order is placed.
- **`/order apple` pages through to the real apples:** it skips the Enchanted Golden Apple and Golden Apple pages, then bids just above the highest Apple order. The item planner pages through the same way.

## What was new in 2.8.0

- **Highest return first:** /sell is used whenever it pays at least as much as an AH listing (and keeps your margin). The /sell price is re-read every 30 minutes, one stack at a time.
- **Apple buying fixed:**
  - Gold and apples are both ordered in the same round, so apples no longer wait for gold to arrive.
  - Apple bids use a $10 outbid with $1 steps instead of gold's $500 and $100 steps.
  - If nobody else is buying, the mod opens the market at your last price.
  - Clear item names in every message.
  - Delivered counts are remembered while collecting, so collected items don't trigger a second collect trip.
- **Faster listing:** several stacks go to empty hotbar slots in one inventory trip, then it scrolls through them.
- **New HUD:**
  - session and run timers,
  - estimated profit and average per hour,
  - balance Start / Now / Net,
  - Last 1m to 1h,
  - Estimate 1h / 6h / 24h from the last 15 minutes,
  - net worth (including money in orders),
  - top orders and bids per item.
  
  It shrinks to fit.
- **Dashboard:**
  - Left / Right / Shift click buttons for phones,
  - tap markers,
  - session and run timers,
  - estimate and net worth cards,
  - an earnings table,
  - Reset session.
- **New settings:** "Outbid other ingredients by" and "HUD size" (F10 and dashboard).
