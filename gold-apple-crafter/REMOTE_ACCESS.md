# Control Room 2.11.2: LAN and private remote access

Your private website: https://aorus-jinxed.tailc6525f.ts.net/

Your PowerShell screenshot confirmed Serve is configured and running in the background. No additional setup command is needed while that configuration remains active.

Install the 2.11.2 jar in the Minecraft 1.21.11 Fabric profile, replacing the previous Gold Crafter jar, then restart Minecraft.

Home network: F10 > Copy LAN. Open that address on a device on the same local subnet. No dashboard token is required.

Away from home, private HTTPS with no dashboard token:
1. Sign in to Tailscale on the Minecraft PC and your phone using your own account/network. Keep Tailscale connected on both.
2. On the PC, open PowerShell (as Administrator if Windows denies access) and run:
   & 'C:\Program Files\Tailscale\tailscale.exe' serve --bg http://127.0.0.1:8765
3. Follow any HTTPS setup link Tailscale prints. Open the https://...ts.net address it prints on your phone. Bookmark it. Minecraft and the PC must remain running.
4. To inspect it later: tailscale serve status
5. To disable this HTTPS listener: tailscale serve --https=443 off

This private site is accessible only through your tailnet according to its access rules. Use Serve, not public Funnel. A GitHub repository or GitHub Pages deployment is not needed. F10 > Copy remote still copies the protected direct Tailscale IP link, which includes the dashboard token; the token-free HTTPS address comes from Serve's output.

Token-free LAN requests require a private source address on the actual local interface subnet and a literal local Host. Cross-site browser requests are rejected. Authenticated Serve access requires a loopback proxy connection, a Tailscale user identity header, a ts.net Host, and matching HTTPS Origin when present. Clients elsewhere still need the original token. Serve identity headers are not supplied by tagged clients; use the direct token link for those.

Verification: Java 21 target compilation and named-to-intermediary remapping passed. Linkage audit resolved 5,808 Minecraft/Fabric/mod member references. LAN/Serve boundary and origin checks passed, as did the dashboard regression checks. The user subsequently enabled Serve; their PowerShell screenshot confirmed its HTTPS URL and background proxy configuration. End-to-end dashboard access and live Minecraft behavior have not been verified by the agent.

GitHub: the previous Copy link used an unpublished launcher URL. The buttons now copy useful direct links. No GitHub repository was created or deployed; GitHub account access remains unconnected in this session.
