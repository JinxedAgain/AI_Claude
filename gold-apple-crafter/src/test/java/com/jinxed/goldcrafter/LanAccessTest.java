package com.jinxed.goldcrafter;
import java.net.InetAddress;
public class LanAccessTest {
 static InetAddress ip(String v) throws Exception {return InetAddress.getByName(v);}
 public static void main(String[] args) throws Exception {
  var local=ip("192.168.1.2");
  assert LanAccess.sameSubnet(ip("192.168.1.9"),local,24);
  assert !LanAccess.sameSubnet(ip("192.168.2.9"),local,24);
  assert !LanAccess.sameSubnet(ip("8.8.8.8"),local,24);
  assert !LanAccess.sameSubnet(ip("100.88.200.33"),ip("100.88.200.34"),24);
  assert !LanAccess.sameSubnet(ip("10.1.1.2"),ip("10.1.1.3"),-1);
  assert LanAccess.sameSubnet(ip("127.0.0.1"),ip("127.0.0.1"),-1);
  assert LanAccess.sameSubnet(ip("10.4.9.2"),ip("10.4.1.3"),16);
  assert !LanAccess.privateV4(ip("172.32.0.1"));
  assert LanAccess.privateV4(ip("172.31.0.1"));
  assert LanAccess.sameOrigin("192.168.1.2:8765",null,null,local,8765);
  assert LanAccess.sameOrigin("192.168.1.2:8765","http://192.168.1.2:8765","same-origin",local,8765);
  assert !LanAccess.sameOrigin("evil.example:8765",null,null,local,8765);
  assert !LanAccess.sameOrigin("192.168.1.2:8765","http://evil.example",null,local,8765);
  assert !LanAccess.sameOrigin("192.168.1.2:8765","null",null,local,8765);
  assert !LanAccess.sameOrigin("192.168.1.2:8765",null,"cross-site",local,8765);
  assert !LanAccess.sameOrigin("192.168.1.2:8765","http://192.168.1.2:8765@evil.example",null,local,8765);
  assert LanAccess.sameOrigin("localhost:8765","http://localhost:8765",null,ip("127.0.0.1"),8765);
  var loop=ip("127.0.0.1");
  assert LanAccess.serveProxy(loop,loop,"owner@example.com","pc.tail.ts.net","https://pc.tail.ts.net","same-origin");
  assert !LanAccess.serveProxy(ip("192.168.1.9"),local,"owner@example.com","pc.tail.ts.net",null,null);
  assert !LanAccess.serveProxy(loop,loop,null,"pc.tail.ts.net",null,null);
  assert !LanAccess.serveProxy(loop,loop,"owner@example.com","pc.tail.ts.net","https://evil.example",null);
  assert !LanAccess.serveProxy(loop,loop,"owner@example.com","pc.tail.ts.net.evil.example",null,null);
  assert !LanAccess.serveProxy(loop,loop,"owner@example.com","pc.tail.ts.net","http://pc.tail.ts.net",null);
  assert !LanAccess.serveProxy(loop,loop,"owner@example.com","pc.tail.ts.net",null,"cross-site");
  System.out.println("PASS: loopback-only Serve identity authentication and HTTPS origin validation.");
  System.out.println("PASS: LAN subnet boundaries, loopback, Tailscale/public rejection, Host validation, cross-site request rejection.");
 }
}
