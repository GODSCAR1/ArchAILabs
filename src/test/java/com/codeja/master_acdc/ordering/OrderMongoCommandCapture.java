package com.codeja.master_acdc.ordering;

import com.mongodb.event.CommandListener;
import com.mongodb.event.CommandStartedEvent;
import java.util.ArrayList;
import java.util.List;

public final class OrderMongoCommandCapture implements CommandListener {
  private static final ThreadLocal<List<String>> COMMANDS = new ThreadLocal<>();

  public static void start() {
    COMMANDS.set(new ArrayList<>());
  }

  public static List<String> commands() {
    var commands = COMMANDS.get();
    return commands == null ? List.of() : List.copyOf(commands);
  }

  public static void stop() {
    COMMANDS.remove();
  }

  @Override
  public void commandStarted(CommandStartedEvent event) {
    var commands = COMMANDS.get();
    if (commands != null) {
      commands.add(event.getCommandName());
    }
  }
}
