package com.meaivision.trading.base.transport.http;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.stream.Collectors;

/** The one encoding of a query, so that what is signed is byte for byte what is sent. */
public final class QueryString {

  private QueryString() {}

  public static String encode(Map<String, String> parameters) {
    return parameters.entrySet().stream()
        .map(entry -> escape(entry.getKey()) + "=" + escape(entry.getValue()))
        .collect(Collectors.joining("&"));
  }

  private static String escape(String text) {
    return URLEncoder.encode(text, StandardCharsets.UTF_8).replace("+", "%20");
  }
}
