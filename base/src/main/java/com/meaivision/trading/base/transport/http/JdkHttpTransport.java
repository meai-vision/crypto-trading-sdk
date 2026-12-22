package com.meaivision.trading.base.transport.http;

import com.meaivision.trading.base.spot.exception.ExchangeUnavailableException;
import com.meaivision.trading.base.spot.exception.OutcomeUnknownException;
import com.meaivision.trading.base.spot.exception.RateLimitedException;
import com.meaivision.trading.base.spot.exception.SpotException;
import java.io.IOException;
import java.net.ConnectException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpConnectTimeoutException;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;

/**
 * {@link HttpTransport} on the JDK's client. Its one decision is what a failure means for the
 * caller: a call that never left or only read may be repeated; a call that changes something and
 * got no clear answer must be looked up first.
 *
 * <p>It logs the method and path only: queries and headers carry keys and signatures.
 */
public final class JdkHttpTransport implements HttpTransport {

  private static final System.Logger LOG = System.getLogger(JdkHttpTransport.class.getName());
  private static final Duration DEFAULT_RETRY_AFTER = Duration.ofMinutes(1);
  private static final int TOO_MANY_REQUESTS = 429;
  private static final int BANNED = 418;
  private static final int REQUEST_TIMEOUT = 408;

  private final URI baseUri;
  private final HttpClient client;
  private final RequestSigner signer;
  private final RateLimiter limiter;
  private final ServerClock clock;
  private final ErrorMapper errors;
  private final Duration timeout;

  private JdkHttpTransport(Builder builder) {
    this.baseUri = builder.baseUri;
    this.client = HttpClient.newBuilder().connectTimeout(builder.timeout).build();
    this.signer = builder.signer;
    this.limiter = builder.limiter;
    this.clock = builder.clock;
    this.errors = builder.errors;
    this.timeout = builder.timeout;
  }

  public static Builder to(URI baseUri, RateLimiter limiter, ErrorMapper errors) {
    return new Builder(baseUri, limiter, errors);
  }

  @Override
  public ApiResponse send(ApiRequest request) {
    limiter.acquire(request.weight());
    ApiResponse response = exchange(request.signed() ? sign(request) : request);
    int status = response.status();
    if (status >= 200 && status < 300) {
      return response;
    }
    throw failure(request, response);
  }

  private ApiRequest sign(ApiRequest request) {
    if (signer == null) {
      throw new IllegalStateException("No keys were given, cannot call " + request.path());
    }
    return signer.sign(request, clock.now());
  }

  private ApiResponse exchange(ApiRequest request) {
    String call = request.method() + " " + request.path();
    LOG.log(System.Logger.Level.DEBUG, call);
    try {
      HttpResponse<String> response =
          client.send(toHttp(request), HttpResponse.BodyHandlers.ofString());
      return new ApiResponse(response.statusCode(), response.body(), response.headers().map());
    } catch (HttpConnectTimeoutException | ConnectException e) {
      // no connection, so nothing was sent
      throw new ExchangeUnavailableException("No connection for " + call, e);
    } catch (IOException e) {
      throw noAnswer(request, "No answer to " + call, e);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw noAnswer(request, "Interrupted during " + call, e);
    }
  }

  private HttpRequest toHttp(ApiRequest request) {
    String query = QueryString.encode(request.query());
    URI uri = baseUri.resolve(request.path() + (query.isEmpty() ? "" : "?" + query));
    HttpRequest.BodyPublisher body =
        request.body() == null
            ? HttpRequest.BodyPublishers.noBody()
            : HttpRequest.BodyPublishers.ofString(request.body());
    HttpRequest.Builder builder =
        HttpRequest.newBuilder(uri).timeout(timeout).method(request.method().name(), body);
    request.headers().forEach(builder::header);
    return builder.build();
  }

  private SpotException failure(ApiRequest request, ApiResponse response) {
    int status = response.status();
    String call = request.method() + " " + request.path() + " answered " + status;
    if (status == TOO_MANY_REQUESTS || status == BANNED) {
      Duration retryAfter = retryAfter(response);
      limiter.pause(retryAfter);
      return new RateLimitedException(call, retryAfter);
    }
    // the exchange gave up waiting: a change may still happen
    if (status >= 500 || status == REQUEST_TIMEOUT) {
      return noAnswer(request, call, null);
    }
    return errors.map(request, response);
  }

  private static SpotException noAnswer(ApiRequest request, String message, Throwable cause) {
    return request.isWrite()
        ? new OutcomeUnknownException(message, cause)
        : new ExchangeUnavailableException(message, cause);
  }

  private static Duration retryAfter(ApiResponse response) {
    return response.headers().entrySet().stream()
        .filter(header -> header.getKey().equalsIgnoreCase("Retry-After"))
        .flatMap(header -> header.getValue().stream())
        .filter(value -> value.matches("\\d+"))
        .map(value -> Duration.ofSeconds(Long.parseLong(value)))
        .findFirst()
        .orElse(DEFAULT_RETRY_AFTER);
  }

  public static final class Builder {
    private final URI baseUri;
    private final RateLimiter limiter;
    private final ErrorMapper errors;
    private RequestSigner signer;
    private ServerClock clock = new ServerClock();
    private Duration timeout = Duration.ofSeconds(10);

    private Builder(URI baseUri, RateLimiter limiter, ErrorMapper errors) {
      this.baseUri = baseUri;
      this.limiter = limiter;
      this.errors = errors;
    }

    /** Needed for signed calls only. */
    public Builder signer(RequestSigner signer, ServerClock clock) {
      this.signer = signer;
      this.clock = clock;
      return this;
    }

    public Builder timeout(Duration timeout) {
      this.timeout = timeout;
      return this;
    }

    public JdkHttpTransport build() {
      return new JdkHttpTransport(this);
    }
  }
}
