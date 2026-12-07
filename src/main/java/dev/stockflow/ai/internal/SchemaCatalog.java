package dev.stockflow.ai.internal;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * Reads the AI views and their comments from the database catalog. The migrations are the single
 * source: adding a view or a comment there changes what the model sees and what the guard allows.
 * Also collects the names of system relations and schemas, which the guard refuses, and of all
 * functions, which the guard refuses in field position ({@code x.f} calls {@code f(x)}).
 * Loaded once, because the schema only changes with a migration, i.e. a restart.
 */
@Component
class SchemaCatalog {

	private final JdbcClient jdbc;
	private final AiProperties properties;
	private volatile AiSchema schema;

	SchemaCatalog(JdbcClient jdbc, AiProperties properties) {
		this.jdbc = jdbc;
		this.properties = properties;
	}

	AiSchema schema() {
		var loaded = schema;
		if (loaded == null) {
			loaded = load();
			schema = loaded;
		}
		return loaded;
	}

	private AiSchema load() {
		record Row(String view, String viewComment, String column, String type, String columnComment) {
		}
		var rows = jdbc.sql("""
				SELECT c.table_name AS view, obj_description(t.oid, 'pg_class') AS view_comment,
				       c.column_name AS column, c.data_type AS type, col_description(t.oid, c.ordinal_position) AS column_comment
				  FROM information_schema.columns c
				  JOIN pg_class t ON t.relname = c.table_name
				  JOIN pg_namespace n ON n.oid = t.relnamespace AND n.nspname = c.table_schema
				 WHERE c.table_schema = :schema
				 ORDER BY c.table_name, c.ordinal_position
				""")
			.param("schema", properties.schema())
			.query(Row.class)
			.list();

		Map<String, List<AiSchema.Column>> columns = new LinkedHashMap<>();
		Map<String, String> comments = new LinkedHashMap<>();
		for (var row : rows) {
			comments.putIfAbsent(row.view(), row.viewComment());
			columns.computeIfAbsent(row.view(), view -> new ArrayList<>())
				.add(new AiSchema.Column(row.column(), row.type(), row.columnComment()));
		}
		var views = columns.entrySet()
			.stream()
			.map(view -> new AiSchema.View(view.getKey(), comments.get(view.getKey()), List.copyOf(view.getValue())))
			.toList();
		if (views.isEmpty()) {
			throw new IllegalStateException("No views in schema " + properties.schema());
		}
		return new AiSchema(properties.schema(), views, systemNames(), functionNames());
	}

	/** Every relation in the system schemas, and every schema except the AI one. */
	private Set<String> systemNames() {
		var relations = jdbc.sql("""
				SELECT c.relname FROM pg_class c JOIN pg_namespace n ON n.oid = c.relnamespace
				 WHERE n.nspname IN ('pg_catalog', 'information_schema')
				""").query(String.class).list();
		var schemas = jdbc.sql("SELECT nspname FROM pg_namespace WHERE nspname <> :schema")
			.param("schema", properties.schema())
			.query(String.class)
			.list();
		var names = new HashSet<String>(relations);
		names.addAll(schemas);
		return names;
	}

	private Set<String> functionNames() {
		return new HashSet<>(jdbc.sql("SELECT DISTINCT proname FROM pg_proc").query(String.class).list());
	}
}
