package com.meaivision.trading.mexc.spot;

import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

/**
 * The little of the protocol buffers wire format that MEXC's pushes need: numbers and texts read by
 * field number. It spares the SDK a code generator and a library for three small messages.
 */
final class ProtoMessage {

  private static final int VARINT = 0;
  private static final int FIXED_64 = 1;
  private static final int BYTES = 2;
  private static final int FIXED_32 = 5;

  private final Map<Integer, Object> fields;

  private ProtoMessage(Map<Integer, Object> fields) {
    this.fields = fields;
  }

  /**
   * @throws IllegalStateException if the bytes are not a message
   */
  static ProtoMessage parse(byte[] data) {
    Map<Integer, Object> fields = new HashMap<>();
    int[] at = {0};
    while (at[0] < data.length) {
      long key = varint(data, at);
      int field = (int) (key >>> 3);
      switch ((int) (key & 7)) {
        case VARINT -> fields.put(field, varint(data, at));
        case BYTES -> fields.put(field, bytes(data, at));
        case FIXED_64 -> skip(data, at, 8);
        case FIXED_32 -> skip(data, at, 4);
        default -> throw new IllegalStateException("Unknown wire type in a message");
      }
    }
    return new ProtoMessage(fields);
  }

  /** A text field, empty where the message has none. */
  String text(int field) {
    Object value = fields.get(field);
    return value instanceof byte[] bytes ? new String(bytes, StandardCharsets.UTF_8) : "";
  }

  /** A number field, zero where the message has none. */
  long number(int field) {
    Object value = fields.get(field);
    return value instanceof Long number ? number : 0;
  }

  Optional<ProtoMessage> message(int field) {
    Object value = fields.get(field);
    return value instanceof byte[] bytes ? Optional.of(parse(bytes)) : Optional.empty();
  }

  private static long varint(byte[] data, int[] at) {
    long value = 0;
    for (int shift = 0; shift < 64; shift += 7) {
      require(data, at, 1);
      byte next = data[at[0]++];
      value |= (long) (next & 0x7f) << shift;
      if (next >= 0) {
        return value;
      }
    }
    throw new IllegalStateException("A number that does not end");
  }

  private static byte[] bytes(byte[] data, int[] at) {
    long length = varint(data, at);
    require(data, at, length);
    byte[] bytes = new byte[(int) length];
    System.arraycopy(data, at[0], bytes, 0, bytes.length);
    at[0] += bytes.length;
    return bytes;
  }

  private static void skip(byte[] data, int[] at, int length) {
    require(data, at, length);
    at[0] += length;
  }

  private static void require(byte[] data, int[] at, long length) {
    if (length < 0 || length > data.length - at[0]) {
      throw new IllegalStateException("A message cut short");
    }
  }
}
