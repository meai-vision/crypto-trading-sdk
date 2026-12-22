package com.meaivision.trading.soak;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.MissingNode;
import com.meaivision.trading.base.util.JsonUtils;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

/** One JSON object a line, appended as things happen, and the same line on the console. */
public final class FileJournal implements Journal {

  private static final String STARTED = "started";
  private static final String FINISHED = "finished";

  private final Path file;
  private int findings;

  public FileJournal(Path file) {
    this.file = file;
  }

  @Override
  public void cycleStarted(Cycle cycle) {
    write(cycle, STARTED, Map.of("entry", cycle.entry().name()));
  }

  @Override
  public void cycleFinished(Cycle cycle, CycleResult result) {
    Map<String, Object> details = new LinkedHashMap<>();
    details.put("exit", result.exit().name());
    details.put("result", result.quoteResult().toPlainString());
    details.put("left", result.baseLeft().toPlainString());
    write(cycle, FINISHED, details);
  }

  @Override
  public void finding(Cycle cycle, String what) {
    findings++;
    write(cycle, "finding", Map.of("what", what));
  }

  @Override
  public void note(Cycle cycle, String what, Map<String, ?> details) {
    write(cycle, what, details);
  }

  @Override
  public Optional<Cycle> unfinished() {
    if (!Files.exists(file)) {
      return Optional.empty();
    }
    Cycle open = null;
    try {
      for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
        JsonNode entry = parsed(line);
        String kind = entry.path("kind").asText();
        if (STARTED.equals(kind)) {
          open =
              new Cycle(
                  entry.path("cycle").asText(),
                  EntryKind.valueOf(entry.path("entry").asText()),
                  Instant.parse(entry.path("since").asText()));
        } else if (FINISHED.equals(kind)) {
          open = null;
        }
      }
    } catch (IOException e) {
      throw new UncheckedIOException("Cannot read the journal " + file, e);
    }
    return Optional.ofNullable(open);
  }

  @Override
  public int findings() {
    return findings;
  }

  /** A line cut short by a power loss is passed over: the run must be able to start again. */
  private static JsonNode parsed(String line) {
    try {
      return JsonUtils.convertToJsonTree(line);
    } catch (RuntimeException e) {
      System.out.println("unreadable journal line: " + line);
      return MissingNode.getInstance();
    }
  }

  private void write(Cycle cycle, String kind, Map<String, ?> details) {
    Map<String, Object> entry = new LinkedHashMap<>();
    entry.put("time", Instant.now().toString());
    entry.put("cycle", cycle.id());
    entry.put("since", cycle.since().toString());
    entry.put("kind", kind);
    entry.putAll(details);
    String line = JsonUtils.convertToJson(entry);
    System.out.println(line);
    try {
      Files.writeString(
          file,
          line + System.lineSeparator(),
          StandardCharsets.UTF_8,
          StandardOpenOption.CREATE,
          StandardOpenOption.APPEND);
    } catch (IOException e) {
      throw new UncheckedIOException("Cannot write the journal " + file, e);
    }
  }
}
