package com.meaivision.trading.mexc.spot;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

class ProtoMessageTest {

  @Test
  void readsNumbersTextsAndMessagesByNumber() {
    byte[] data =
        new ProtoWriter()
            .text(1, "канал")
            .number(6, 1_700_000_000_000L)
            .message(304, new ProtoWriter().text(2, "id"))
            .toBytes();

    ProtoMessage message = ProtoMessage.parse(data);

    assertEquals("канал", message.text(1));
    assertEquals(1_700_000_000_000L, message.number(6));
    assertEquals("id", message.message(304).orElseThrow().text(2));
    assertEquals("", message.text(9));
  }

  @Test
  void aMessageCutShortIsRefused() {
    byte[] whole = new ProtoWriter().text(1, "channel").toBytes();
    byte[] cut = java.util.Arrays.copyOf(whole, whole.length - 2);

    assertThrows(IllegalStateException.class, () -> ProtoMessage.parse(cut));
  }
}
