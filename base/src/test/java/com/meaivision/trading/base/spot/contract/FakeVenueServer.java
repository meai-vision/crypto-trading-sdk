package com.meaivision.trading.base.spot.contract;

import com.meaivision.trading.base.transport.stream.StreamConnection;
import com.meaivision.trading.base.transport.stream.StreamConnector;
import com.meaivision.trading.base.transport.stream.StreamHandler;
import com.meaivision.trading.base.util.JsonUtils;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.UnaryOperator;

/**
 * The plumbing of a fake exchange: REST over a local HTTP server and a stream held in memory. The
 * protocol on top of it belongs to each adapter's tests.
 */
public final class FakeVenueServer implements AutoCloseable {

  static {
    // without it every answer of the JDK's server waits for a delayed acknowledgement
    System.setProperty("sun.net.httpserver.nodelay", "true");
  }

  /** A call as it arrived; {@code header} returns null for one that was not sent. */
  public record Request(
      String method,
      String path,
      Map<String, String> query,
      String rawQuery,
      String body,
      UnaryOperator<String> header) {}

  /** The status and the object to be written as JSON. */
  public record Answer(int status, Object body) {}

  private final ExecutorService threads = Executors.newCachedThreadPool();
  private final List<String> calls = new ArrayList<>();
  private final Function<Request, Answer> protocol;
  private final Consumer<String> fromClient;
  private final HttpServer server;
  private StreamHandler stream;

  /** When set, the next change is carried out but answered with this instead. */
  private String lostAnswer;

  private int lostStatus;

  public FakeVenueServer(Function<Request, Answer> protocol, Consumer<String> fromClient) {
    this.protocol = protocol;
    this.fromClient = fromClient;
    try {
      server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    } catch (IOException e) {
      throw new IllegalStateException(e);
    }
    server.createContext("/", this::serve);
    server.setExecutor(threads);
    server.start();
  }

  public URI rest() {
    return URI.create("http://127.0.0.1:" + server.getAddress().getPort());
  }

  public StreamConnector connector() {
    return handler -> {
      stream = handler;
      return new StreamConnection() {
        @Override
        public void send(String text) {
          fromClient.accept(text);
        }

        @Override
        public void ping() {}

        @Override
        public void close() {}
      };
    };
  }

  /** A message to the client, as it is. */
  public void push(String message) {
    stream.onMessage(message);
  }

  public void pushBinary(byte[] message) {
    stream.onBinary(message);
  }

  public void pushJson(Object message) {
    push(JsonUtils.convertToJson(message));
  }

  public void answerNextWriteWith(int status, String body) {
    lostStatus = status;
    lostAnswer = body;
  }

  /** Method and path of every call so far. */
  public List<String> calls() {
    synchronized (calls) {
      return List.copyOf(calls);
    }
  }

  @Override
  public void close() {
    server.stop(0);
    threads.shutdownNow();
  }

  private void serve(HttpExchange exchange) throws IOException {
    String method = exchange.getRequestMethod();
    String path = exchange.getRequestURI().getPath();
    String rawQuery = exchange.getRequestURI().getRawQuery();
    String sent = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
    synchronized (calls) {
      calls.add(method + " " + path);
    }
    Answer answer =
        protocol.apply(
            new Request(
                method,
                path,
                parse(rawQuery),
                rawQuery,
                sent,
                exchange.getRequestHeaders()::getFirst));
    int status = answer.status();
    String body = JsonUtils.convertToJson(answer.body());
    if (lostAnswer != null && !method.equals("GET")) {
      status = lostStatus;
      body = lostAnswer;
      lostAnswer = null;
    }
    byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
    exchange.sendResponseHeaders(status, bytes.length);
    exchange.getResponseBody().write(bytes);
    exchange.close();
  }

  private static Map<String, String> parse(String raw) {
    Map<String, String> query = new LinkedHashMap<>();
    if (raw != null) {
      for (String pair : raw.split("&")) {
        int equals = pair.indexOf('=');
        query.put(
            pair.substring(0, equals),
            URLDecoder.decode(pair.substring(equals + 1), StandardCharsets.UTF_8));
      }
    }
    return query;
  }
}
