package dev.stockflow;

import org.junit.jupiter.api.Test;
import org.springframework.modulith.core.ApplicationModules;
import org.springframework.modulith.docs.Documenter;

/** Fails the build if a module reaches into another module's internals or a cycle appears. */
class ModularityTests {

	private final ApplicationModules modules = ApplicationModules.of(StockflowApplication.class);

	@Test
	void modulesRespectBoundaries() {
		modules.verify();
	}

	/** Writes C4 / PlantUML component diagrams to target/spring-modulith-docs. */
	@Test
	void generatesModuleDocumentation() {
		new Documenter(modules).writeDocumentation();
	}
}
