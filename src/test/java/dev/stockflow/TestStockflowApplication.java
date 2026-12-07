package dev.stockflow;

import org.springframework.boot.SpringApplication;

/** Local run with throwaway containers, demo data and the demo sign-ins. */
public class TestStockflowApplication {

	public static void main(String[] args) {
		SpringApplication.from(StockflowApplication::main)
			.with(TestcontainersConfiguration.class)
			.withAdditionalProfiles("demo")
			.run(args);
	}

}
