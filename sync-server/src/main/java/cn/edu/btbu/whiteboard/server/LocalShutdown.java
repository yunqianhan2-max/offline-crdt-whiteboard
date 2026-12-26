package cn.edu.btbu.whiteboard.server;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Profile;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/** Handles shutdown requests from the Windows launcher through its local state directory. */
@Component
@Profile("local-mysql")
final class LocalShutdown {
    private static final Logger log = LoggerFactory.getLogger(LocalShutdown.class);

    @EventListener
    void watch(ApplicationReadyEvent event) {
        String directory = System.getenv("WHITEBOARD_LOCAL_STATE");
        if (directory == null || directory.isBlank()) return;
        Path request = Path.of(directory, "shutdown-" + ProcessHandle.current().pid() + ".request");
        ConfigurableApplicationContext context = event.getApplicationContext();
        Thread watcher = new Thread(() -> {
            while (context.isActive()) {
                try {
                    if (Files.deleteIfExists(request)) {
                        context.close();
                        return;
                    }
                    Thread.sleep(250);
                } catch (IOException failure) {
                    log.warn("Cannot read the local shutdown request", failure);
                    return;
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    return;
                }
            }
        }, "whiteboard-local-shutdown");
        watcher.setDaemon(true);
        watcher.start();
    }
}
