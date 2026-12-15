package tgm.ac.at.floodmonitor;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.scheduling.annotation.EnableScheduling;

import java.time.Clock;

@SpringBootApplication
@EnableScheduling
public class FloodmonitorApplication {
	public static void main(String[] args) {
		SpringApplication.run(FloodmonitorApplication.class, args);
	}

	/** Zentrale Uhr: in Tests durch eine steuerbare Uhr ersetzbar (veraltete Messungen pruefen). */
	@Bean
	public Clock clock() {
		return Clock.systemUTC();
	}

}
