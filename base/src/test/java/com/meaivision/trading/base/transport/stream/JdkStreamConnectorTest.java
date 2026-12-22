package com.meaivision.trading.base.transport.stream;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.BufferedReader;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.Base64;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Against a WebSocket server of a few lines: the JDK has none. */
class JdkStreamConnectorTest {

  private static final int TEXT_FIRST = 0x01;
  private static final int TEXT_LAST = 0x80;
  private static final int BINARY = 0x82;
  private static final int PING = 0x89;

  private final BlockingQueue<String> heard = new LinkedBlockingQueue<>();
  private final BlockingQueue<String> sentToServer = new LinkedBlockingQueue<>();
  private ServerSocket server;
  private Socket peer;
  private OutputStream out;
  private Thread accepting;

  @BeforeEach
  void serve() throws IOException {
    server = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
    accepting = Thread.ofPlatform().daemon().start(this::accept);
  }

  @AfterEach
  void stop() throws IOException {
    if (peer != null) {
      peer.close();
    }
    server.close();
  }

  private void accept() {
    try {
      peer = server.accept();
      var reader =
          new BufferedReader(
              new InputStreamReader(peer.getInputStream(), StandardCharsets.US_ASCII));
      String key = null;
      for (String line = reader.readLine(); !line.isEmpty(); line = reader.readLine()) {
        if (line.toLowerCase().startsWith("sec-websocket-key:")) {
          key = line.substring(line.indexOf(':') + 1).trim();
        }
      }
      out = peer.getOutputStream();
      out.write(
          ("HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n"
                  + "Sec-WebSocket-Accept: "
                  + acceptOf(key)
                  + "\r\n\r\n")
              .getBytes(StandardCharsets.US_ASCII));
      out.flush();
    } catch (IOException e) {
      sentToServer.add("server failed: " + e);
    }
  }

  private static String acceptOf(String key) {
    try {
      byte[] hash =
          MessageDigest.getInstance("SHA-1")
              .digest(
                  (key + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11")
                      .getBytes(StandardCharsets.US_ASCII));
      return Base64.getEncoder().encodeToString(hash);
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }

  private void frame(int first, String payload) throws IOException {
    byte[] bytes = payload.getBytes(StandardCharsets.UTF_8);
    out.write(first);
    out.write(bytes.length);
    out.write(bytes);
    out.flush();
  }

  /** The next frame of the client, which masks what it sends. */
  private String clientFrame() throws IOException {
    DataInputStream in = new DataInputStream(peer.getInputStream());
    int opcode = in.readUnsignedByte() & 0x0f;
    int length = in.readUnsignedByte() & 0x7f;
    byte[] mask = in.readNBytes(4);
    byte[] payload = in.readNBytes(length);
    for (int i = 0; i < payload.length; i++) {
      payload[i] ^= mask[i % 4];
    }
    return opcode + ":" + new String(payload, StandardCharsets.UTF_8);
  }

  private StreamConnection open() throws InterruptedException {
    StreamConnection connection =
        new JdkStreamConnector(
                URI.create("ws://127.0.0.1:" + server.getLocalPort()), Duration.ofSeconds(5))
            .connect(
                new StreamHandler() {
                  @Override
                  public void onMessage(String text) {
                    heard.add("message " + text);
                  }

                  @Override
                  public void onAlive() {
                    heard.add("alive");
                  }

                  @Override
                  public void onClosed(String reason) {
                    heard.add("closed " + reason);
                  }
                });
    accepting.join();
    return connection;
  }

  private String next() throws InterruptedException {
    return heard.poll(5, TimeUnit.SECONDS);
  }

  @Test
  void messagesInPartsPingsAndSendingWork() throws Exception {
    StreamConnection connection = open();

    frame(TEXT_FIRST, "hel");
    frame(TEXT_LAST, "lo");
    assertEquals("message hello", next());
    frame(PING, "");
    assertEquals("alive", next());
    assertEquals("10:", clientFrame());
    connection.send("subscribe");
    assertEquals("1:subscribe", clientFrame());
  }

  @Test
  void aBinaryFrameIsNotDroppedInSilence() throws Exception {
    open();

    frame(BINARY, "x");

    assertEquals("closed binary frames are not supported", next());
  }
}
