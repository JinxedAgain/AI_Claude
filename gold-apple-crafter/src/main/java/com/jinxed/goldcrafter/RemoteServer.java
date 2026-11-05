package com.jinxed.goldcrafter;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.Click;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.input.KeyInput;
import net.minecraft.client.input.MouseInput;
import net.minecraft.client.texture.NativeImage;
import net.minecraft.client.util.ScreenshotRecorder;
import org.lwjgl.glfw.GLFW;

import java.io.InputStream;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * Tiny token-protected web server for the remote dashboard.
 * Direct private-LAN requests need no token. Other requests require a token. Game state is only touched on the game thread.
 */
final class RemoteServer {
    private RemoteServer() {}

    /** Non-null while the dashboard is listening (kept as Object so this class loads even without jdk.httpserver). */
    static Object server;
    static String error = "";
    static volatile byte[] screenPng;
    static volatile long screenViewedAt, screenCapturedAt;
    static volatile boolean capturing;

    static void start() {
        if (!GoldCrafter.settings.remoteEnabled || server != null) return;
        try { Web.start(); }
        catch (Throwable t) { error = "web server unavailable (" + t + ")"; server = null; Service.log("Dashboard failed to start: " + t); }
    }

    /** Tailscale hands out 100.64.0.0 - 100.127.255.255. */
    static boolean isTailscale(String ip) {
        if (!ip.startsWith("100.")) return false;
        try { int b = Integer.parseInt(ip.split("\\.")[1]); return b >= 64 && b <= 127; } catch (Exception e) { return false; }
    }

    /** The dashboard link through Tailscale (works away from home), or null if Tailscale isn't running on this PC. */
    static String tailscaleUrl() {
        long now = System.currentTimeMillis();
        if (now - tsCheckedAt < 30_000) return tsUrl; // listing network adapters is slow: at most every 30 s
        tsCheckedAt = now; tsUrl = null;
        for (String u : urls()) { String host = u.replaceFirst("^http://", "").replaceFirst(":.*$", ""); if (isTailscale(host)) { tsUrl = u; break; } }
        return tsUrl;
    }
    private static long tsCheckedAt, lanCheckedAt;
    private static String lanUrl;

    /** Token-free LAN link (checked at most every 30 s, like the Tailscale one). */
    static String lanUrl() {
        long now = System.currentTimeMillis();
        if (now - lanCheckedAt < 30_000) return lanUrl;
        lanCheckedAt = now;
        lanUrl = urls().stream().filter(u -> !u.contains("?token=") && !u.contains("127.0.0.1")).findFirst().orElse(null);
        return lanUrl;
    }
    private static String tsUrl;

    /** Right-click the crafting table the bot remembers (opens it, doesn't start). */
    static String openTable(MinecraftClient c) {
        if (c.player == null || c.interactionManager == null) return "Not in a world.";
        var hit = Service.savedTable(c);
        if (hit == null) return "No crafting table remembered within reach - press F7 at one in game first.";
        if (c.currentScreen != null) { c.player.closeHandledScreen(); c.setScreen(null); }
        c.interactionManager.interactBlock(c.player, net.minecraft.util.Hand.MAIN_HAND, hit);
        return "Opened the crafting table.";
    }

    /** Addresses the dashboard can be opened at (Tailscale 100.x first, then LAN). */
    static List<String> urls() {
        List<String> out = new ArrayList<>();
        Settings s = GoldCrafter.settings;
        try {
            for (NetworkInterface ni : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!ni.isUp() || ni.isLoopback()) continue;
                for (InetAddress a : Collections.list(ni.getInetAddresses())) {
                    if (!(a instanceof Inet4Address)) continue;
                    String ip = a.getHostAddress();
                    String url = "http://" + ip + ":" + s.remotePort + "/" + (LanAccess.privateV4(a) ? "" : "?token=" + s.remoteToken);
                    if (isTailscale(ip) || ni.getDisplayName().toLowerCase().contains("tailscale")) out.add(0, url); else out.add(url);
                }
            }
        } catch (Exception ignored) {}
        out.add("http://127.0.0.1:" + s.remotePort + "/");
        return out;
    }

    /** Everything that touches com.sun.net.httpserver lives here, so a Java without that module only disables the dashboard. */
    static final class Web {
        private Web() {}
        static void start() throws Exception {
            Settings s = GoldCrafter.settings;
            {
                HttpServer http = HttpServer.create(new InetSocketAddress(s.remoteBind, s.remotePort), 16);
                http.setExecutor(Executors.newFixedThreadPool(2, r -> { Thread t = new Thread(r, "goldcrafter-web"); t.setDaemon(true); return t; }));
                http.createContext("/", Web::handle);
                http.start();
                server = http;
                Service.log("Dashboard on port " + s.remotePort + ".");
            }
        }

    
        static Map<String, String> params(HttpExchange ex) throws Exception {
            Map<String, String> m = new HashMap<>();
            parse(ex.getRequestURI().getRawQuery(), m);
            if ("POST".equalsIgnoreCase(ex.getRequestMethod())) {
                try (InputStream in = ex.getRequestBody()) { parse(new String(in.readNBytes(16_384), StandardCharsets.UTF_8), m); }
            }
            return m;
        }

        static void parse(String q, Map<String, String> m) {
            if (q == null || q.isEmpty()) return;
            for (String kv : q.split("&")) {
                int i = kv.indexOf('=');
                String k = URLDecoder.decode(i < 0 ? kv : kv.substring(0, i), StandardCharsets.UTF_8);
                String v = i < 0 ? "" : URLDecoder.decode(kv.substring(i + 1), StandardCharsets.UTF_8);
                m.put(k, v);
            }
        }

        static void send(HttpExchange ex, int code, String type, byte[] body) throws Exception {
            ex.getResponseHeaders().set("Content-Type", type);
            ex.getResponseHeaders().set("Cache-Control", "no-store");
            ex.getResponseHeaders().set("X-Content-Type-Options", "nosniff");
            ex.getResponseHeaders().set("Referrer-Policy", "no-referrer");
            ex.sendResponseHeaders(code, body.length);
            ex.getResponseBody().write(body);
            ex.close();
        }

        static void text(HttpExchange ex, int code, String msg) throws Exception {
            send(ex, code, "application/json; charset=utf-8", Settings.GSON.toJson(Map.of("message", msg)).getBytes(StandardCharsets.UTF_8));
        }

        static boolean authorized(HttpExchange ex, Map<String, String> p) {
            InetAddress peer = ex.getRemoteAddress().getAddress();
            InetAddress local = ex.getLocalAddress().getAddress();
            if (LanAccess.serveProxy(peer, local, ex.getRequestHeaders().getFirst("Tailscale-User-Login"),
                ex.getRequestHeaders().getFirst("Host"), ex.getRequestHeaders().getFirst("Origin"),
                ex.getRequestHeaders().getFirst("Sec-Fetch-Site"))) return true;
            int prefix = -1;
            try {
                NetworkInterface ni = NetworkInterface.getByInetAddress(local);
                if (ni != null) for (var a : ni.getInterfaceAddresses())
                    if (a.getAddress().equals(local)) { prefix = a.getNetworkPrefixLength(); break; }
            } catch (Exception ignored) {}
            if (LanAccess.sameSubnet(peer, local, prefix) &&
                LanAccess.sameOrigin(ex.getRequestHeaders().getFirst("Host"), ex.getRequestHeaders().getFirst("Origin"),
                    ex.getRequestHeaders().getFirst("Sec-Fetch-Site"), local, ex.getLocalAddress().getPort())) return true;
            String given = ex.getRequestHeaders().getFirst("X-Token");
            if (given == null) given = p.get("token");
            if (given == null) return false;
            return MessageDigest.isEqual(given.getBytes(StandardCharsets.UTF_8), GoldCrafter.settings.remoteToken.getBytes(StandardCharsets.UTF_8));
        }

        /** Run something on the game thread and wait (briefly) for its result. */
        static String onGame(java.util.function.Function<MinecraftClient, String> job) {
            MinecraftClient c = MinecraftClient.getInstance();
            CompletableFuture<String> f = new CompletableFuture<>();
            c.execute(() -> { try { f.complete(job.apply(c)); } catch (Exception e) { f.complete("Error: " + e.getMessage()); } });
            try { return f.get(3, TimeUnit.SECONDS); } catch (Exception e) { return "Timed out waiting for the game."; }
        }

        static void handle(HttpExchange ex) {
            try {
                String path = ex.getRequestURI().getPath();
                Map<String, String> p = params(ex);
                if (!authorized(ex, p)) {
                    Thread.sleep(750); // slow down token guessing
                    if (path.equals("/")) send(ex, 401, "text/html; charset=utf-8", "<h1>Gold Crafter</h1><p>Use Copy LAN in F10 on your home network, or Copy remote for the protected Tailscale link.</p>".getBytes(StandardCharsets.UTF_8));
                    else text(ex, 401, "Wrong or missing token.");
                    return;
                }
                boolean post = "POST".equalsIgnoreCase(ex.getRequestMethod());
                switch (path) {
                    case "/" -> {
                        byte[] html;
                        try (InputStream in = RemoteServer.class.getResourceAsStream("/assets/goldcrafter/web/index.html")) { html = in.readAllBytes(); }
                        send(ex, 200, "text/html; charset=utf-8", html);
                    }
                    case "/api/status" -> send(ex, 200, "application/json; charset=utf-8", Service.statusJson.getBytes(StandardCharsets.UTF_8));
                    case "/api/history" -> send(ex, 200, "application/json; charset=utf-8", PriceHistory.json.getBytes(StandardCharsets.UTF_8));
                    case "/api/screen.png" -> {
                        screenViewedAt = System.currentTimeMillis();
                        byte[] png = screenPng;
                        if (!GoldCrafter.settings.screenShare) text(ex, 403, "Screen sharing is off in F10.");
                        else if (png == null) text(ex, 503, "No capture yet - keep the page open a second.");
                        else send(ex, 200, "image/png", png);
                    }
                    case "/api/action" -> {
                        if (!post) { text(ex, 405, "POST only."); return; }
                        String name = p.remove("name"); p.remove("token");
                        text(ex, 200, onGame(c -> Service.action(c, name == null ? "" : name, p)));
                    }
                    case "/api/click" -> {
                        if (!post) { text(ex, 405, "POST only."); return; }
                        double fx = Double.parseDouble(p.getOrDefault("x", "-1")), fy = Double.parseDouble(p.getOrDefault("y", "-1"));
                        int button = Integer.parseInt(p.getOrDefault("button", "0"));
                        boolean shift = "1".equals(p.get("shift")) || "true".equalsIgnoreCase(p.get("shift"));
                        text(ex, 200, onGame(c -> click(c, fx, fy, button, shift)));
                    }
                    case "/api/key" -> {
                        if (!post) { text(ex, 405, "POST only."); return; }
                        String key = p.getOrDefault("key", "");
                        text(ex, 200, onGame(c -> key(c, key)));
                    }
                    case "/api/command" -> {
                        if (!post) { text(ex, 405, "POST only."); return; }
                        String cmd = p.getOrDefault("cmd", "").strip();
                        text(ex, 200, onGame(c -> command(c, cmd)));
                    }
                    default -> text(ex, 404, "Not found.");
                }
            } catch (Exception e) {
                try { text(ex, 500, "Error: " + e.getMessage()); } catch (Exception ignored) {}
            }
        }


    }

    // ------------------------------------------------------------------ remote input (game thread)

    /** A click on the shared picture: left (0) or right (1), optionally with Shift held (moves a whole stack in menus). */
    static String click(MinecraftClient c, double fx, double fy, int button, boolean shift) {
        if (fx < 0 || fx > 1 || fy < 0 || fy > 1) return "Click outside the picture.";
        Screen screen = c.currentScreen;
        if (screen == null) {
            // In the world: Right click = use what you're looking at (opens a crafting table, chest...). Left click is off.
            if (button != 1) return "Left-click in the world is off (it would hit or break things). Use Right click, or Open table / Start.";
            if (c.player == null || c.interactionManager == null) return "Not in a world.";
            if (!(c.crosshairTarget instanceof net.minecraft.util.hit.BlockHitResult hit) || hit.getType() != net.minecraft.util.hit.HitResult.Type.BLOCK)
                return "You're not looking at a block. Use Open table (opens the crafting table the bot remembers).";
            if (GoldCrafter.running) GoldCrafter.stop(c, "Stopped for a remote right-click.");
            c.interactionManager.interactBlock(c.player, net.minecraft.util.Hand.MAIN_HAND, hit);
            Service.log("Remote right-click on " + c.world.getBlockState(hit.getBlockPos()).getBlock().getName().getString() + ".");
            return "Right-clicked " + c.world.getBlockState(hit.getBlockPos()).getBlock().getName().getString() + ".";
        }
        if (GoldCrafter.running) GoldCrafter.stop(c, "Stopped for a remote click.");
        double gx = fx * c.getWindow().getScaledWidth(), gy = fy * c.getWindow().getScaledHeight();
        Click click = new Click(gx, gy, new MouseInput(button == 1 ? 1 : 0, shift ? GLFW.GLFW_MOD_SHIFT : 0));
        screen.mouseClicked(click, false);
        if (c.currentScreen == screen) screen.mouseReleased(click);
        String kind = (shift ? "Shift-" : "") + (button == 1 ? "right-click" : "click");
        Service.log("Remote " + kind + " at " + Math.round(gx) + "," + Math.round(gy) + ".");
        return kind.substring(0, 1).toUpperCase() + kind.substring(1) + "ed.";
    }

    static String key(MinecraftClient c, String key) {
        int code = switch (key.toLowerCase()) {
            case "escape" -> GLFW.GLFW_KEY_ESCAPE;
            case "enter" -> GLFW.GLFW_KEY_ENTER;
            case "e" -> GLFW.GLFW_KEY_E;
            default -> -1;
        };
        if (key.equalsIgnoreCase("f7")) return Service.action(c, GoldCrafter.running ? "stop" : "start", Map.of());
        if (code < 0) return "Unsupported key.";
        if (c.currentScreen != null) {
            if (GoldCrafter.running) GoldCrafter.stop(c, "Stopped for remote key press.");
            c.currentScreen.keyPressed(new KeyInput(code, 0, 0));
            return "Pressed " + key + ".";
        }
        if (code == GLFW.GLFW_KEY_E && c.player != null) { c.setScreen(new net.minecraft.client.gui.screen.ingame.InventoryScreen(c.player)); return "Opened inventory."; }
        return "No menu open.";
    }

    static String command(MinecraftClient c, String cmd) {
        if (cmd.isEmpty()) return "Type a command or message.";
        if (c.getNetworkHandler() == null) return "Not connected.";
        if (cmd.length() > 256) return "Too long.";
        if (cmd.startsWith("/")) { c.getNetworkHandler().sendChatCommand(cmd.substring(1)); Service.log("Remote command: " + cmd); return "Sent " + cmd; }
        c.getNetworkHandler().sendChatMessage(cmd);
        Service.log("Remote chat message sent.");
        return "Sent message.";
    }

    // ------------------------------------------------------------------ screen capture (game thread, only while the page is watching)

    static void tickCapture(MinecraftClient c) {
        long now = System.currentTimeMillis();
        if (server == null || !GoldCrafter.settings.screenShare || capturing) return;
        if (now - screenViewedAt > 10_000 || now - screenCapturedAt < 1000) return;
        screenCapturedAt = now; capturing = true;
        try {
            ScreenshotRecorder.takeScreenshot(c.getFramebuffer(), 2, image -> {
                try {
                    Path tmp = Files.createTempFile("goldcrafter-screen", ".png");
                    image.writeTo(tmp);
                    screenPng = Files.readAllBytes(tmp);
                    Files.deleteIfExists(tmp);
                } catch (Exception ignored) {
                } finally { image.close(); capturing = false; }
            });
        } catch (Exception e) { capturing = false; }
    }
}
