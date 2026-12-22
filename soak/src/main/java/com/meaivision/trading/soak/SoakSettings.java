package com.meaivision.trading.soak;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.meaivision.trading.base.spot.model.Instrument;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;

/** What a run trades and how patient it is; see {@code soak.yml} for the meaning of each value. */
public record SoakSettings(
    String base,
    String quote,
    BigDecimal orderValue,
    BigDecimal takePercent,
    BigDecimal stopPercent,
    BigDecimal entryOffsetPercent,
    Duration entryWait,
    Duration maxHolding,
    Duration pause,
    Duration poll,
    Duration eventPatience,
    Duration runFor) {

  private static final ObjectMapper YAML =
      new ObjectMapper(new YAMLFactory())
          .registerModule(new JavaTimeModule())
          .enable(DeserializationFeature.FAIL_ON_MISSING_CREATOR_PROPERTIES);

  public Instrument instrument() {
    return new Instrument(base, quote);
  }

  /** The file, or the defaults shipped with the program when there is none. */
  public static SoakSettings load(Path file) {
    try (InputStream settings =
        Files.exists(file)
            ? Files.newInputStream(file)
            : SoakSettings.class.getResourceAsStream("/soak.yml")) {
      return YAML.readValue(settings, SoakSettings.class);
    } catch (IOException e) {
      throw new UncheckedIOException("Cannot read the settings " + file, e);
    }
  }
}
