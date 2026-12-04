package lamma;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

// Starts the web server. Open http://localhost:8080 after running.
@SpringBootApplication
public class LammaApplication {
    public static void main(String[] args) {
        SpringApplication.run(LammaApplication.class, args);
    }
}
