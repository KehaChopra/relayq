package io.github.kehachopra.relayq;

import io.github.kehachopra.relayq.receiver.TestReceiver;
import java.io.IOException;
import java.util.Arrays;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

@SpringBootApplication
@ConfigurationPropertiesScan
public class RelayQApplication {
    public static void main(String[] args) throws IOException {
        if (args.length > 0 && args[0].equals("receiver")) {
            TestReceiver.main(Arrays.copyOfRange(args, 1, args.length));
            return;
        }
        SpringApplication.run(RelayQApplication.class, args);
    }
}
