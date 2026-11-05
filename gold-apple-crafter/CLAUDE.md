# Gold Apple Crafter - project notes

Client-side Fabric mod for **Minecraft 1.21.11** (last obfuscated version) used on **DonutSMP**.
Crafts golden apples (or any crafting-table item), restocks from /orders, places buy orders, sells on /ah or /sell
(whichever pays more), HUD panel and a web "Control Room" (port 8765, token, reached over Tailscale 100.88.200.34).
Full behaviour: `HOW_IT_WORKS.md`. Owner prefers fewer tokens: batch changes, skip screenshots/docs unless asked.

## Build
- `python build.py [cache]` -> `build/libs/gold-apple-crafter-<version>-mc1.21.11.jar` (bump version in `src/main/resources/fabric.mod.json`).
- Needs the `.build-cache` folder (Mojang/Fabric jars, NOT in git): on the owner's PC at
  `C:\Users\Jinxed\Downloads\Auction_Helper_Basic_1.21.11_source\source\.build-cache` (or `../.build-cache`).
- Code uses **yarn names**, remapped named->intermediary with tiny-remapper. Reflection must use MappingResolver
  (see `GoldCrafter.menuOrigin`). Optional check: the LinkageAudit (ASM) verifying every MC/Fabric reference exists.
- Deliver: jar + source zip into the folder above (owner copies the jar into the Modrinth "Donut Mods" profile).

## Files
GoldCrafter (state machine: craft, restock, orders, sell) - Product (recipes) - Settings (config, money parsing,
margin maths, chat parsers) - Service (stats, balance, earnings, net worth, rejoin/maintenance, dashboard actions) -
HudPanel/HudLayout (HUD; layout has no MC types) - RemoteServer (web) - PriceHistory - Planner/PlannerScreen (F4) -
GoldConfigScreen (F10) - resources/assets/goldcrafter/web/index.html (dashboard).

## DonutSMP facts (verified by the owner)
- /orders: bottom-row chest -> "Orders -> Your Orders"; order -> Edit Order (collect chest, Cancel -> "Cancel Order" -> Confirm).
  "You have no items to collect". Tooltips: "$54.1K each", "1.3K/3.6K Delivered" (never goes down), "Order Completed",
  "Order Canceled" (stays only while it still holds items). Prices shown with 1 decimal truncated ("53K" = 53,000-53,099).
- /order <item>: lists every matching item; for "apple" the first pages are Enchanted/Golden Apples -> page with the
  bottom-right arrow. New Order dialogs: Choose Item / How many? / Price per item? / Review Order / Create Order.
- /ah sell <price> -> dialog "Are you sure you want to sell this?" Yes; chat "You listed ..."; "You have too many listed items".
  /ah -> "Your Items" (gray glass = free slots). /sell chest: green pane in the last slot, price in the item tooltip.
- /bal: "You have $ 189,170,345". Sidebar scoreboard shows the live balance (used instead of /bal).
- Never click the Steal/Store buttons (another mod). Keep $50M in /bal; never buy below a 5% margin.
