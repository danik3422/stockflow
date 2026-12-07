package dev.stockflow.ai.internal;

import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * The views questions may read, as the model sees them (names, columns, types, descriptions), the
 * names of system relations and schemas a query must never mention, and the names of all database
 * functions (PostgreSQL also calls a function written as a field, {@code x.f} meaning {@code f(x)}).
 */
record AiSchema(String name, List<View> views, Set<String> viewNames, Set<String> columnNames,
		Set<String> systemNames, Set<String> functionNames) {

	AiSchema(String name, List<View> views, Set<String> systemNames, Set<String> functionNames) {
		this(name, List.copyOf(views), views.stream().map(View::name).collect(Collectors.toUnmodifiableSet()),
				views.stream()
					.flatMap(view -> view.columns().stream())
					.map(Column::name)
					.collect(Collectors.toUnmodifiableSet()),
				Set.copyOf(systemNames), Set.copyOf(functionNames));
	}

	record View(String name, String description, List<Column> columns) {
	}

	record Column(String name, String type, String description) {
	}

	/** Compact text for the prompt, one view per paragraph. */
	String describe() {
		return views.stream().map(AiSchema::describe).collect(Collectors.joining("\n\n"));
	}

	private static String describe(View view) {
		var text = new StringBuilder(view.name());
		if (view.description() != null) {
			text.append(" -- ").append(view.description());
		}
		for (var column : view.columns()) {
			text.append("\n  ").append(column.name()).append(' ').append(column.type());
			if (column.description() != null) {
				text.append(" -- ").append(column.description());
			}
		}
		return text.toString();
	}
}
