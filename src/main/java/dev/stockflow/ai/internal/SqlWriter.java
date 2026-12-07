package dev.stockflow.ai.internal;

import java.time.Clock;
import java.time.LocalDate;
import java.util.regex.Pattern;

import org.springframework.stereotype.Component;

/** Asks the model for SQL. The model sees the schema description and the question, never data. */
@Component
class SqlWriter {

	private static final String INSTRUCTIONS = """
			You write one PostgreSQL SELECT query that answers the user's question about an online shop.

			Rules:
			- Use only these views and columns; do not invent others:

			%s

			- Write exactly one SELECT (WITH is allowed). Never modify data.
			- Use plain view names (products, not ai.products).
			- Products are named by products.name. To filter by a product name, join products on sku.
			  When the answer lists products, include both sku and name.
			- Allowed functions: %s. No others.
			- Today is %s in the shop's time zone; CURRENT_DATE gives the same date.
			- Give columns short readable aliases. Add ORDER BY when the order matters. LIMIT large lists.
			- Answer with the SQL only: no explanation, no markdown.
			""";

	/** A markdown code block with any language tag; the closing fence may be missing if the reply was cut off. */
	private static final Pattern CODE_BLOCK = Pattern.compile("```[a-zA-Z]*\\s*(.*?)(?:```|$)", Pattern.DOTALL);

	private final LanguageModel model;
	private final AiProperties properties;
	private final Clock clock;

	SqlWriter(LanguageModel model, AiProperties properties, Clock clock) {
		this.model = model;
		this.properties = properties;
		this.clock = clock;
	}

	String write(String question, AiSchema schema) {
		return extractSql(model.complete(instructions(schema), question));
	}

	/** Second chance: shows the model its failed query and why it failed. */
	String repair(String question, AiSchema schema, String failedSql, String problem) {
		var input = """
				Question: %s

				Your previous query:
				%s

				It was rejected: %s

				Write a corrected query.""".formatted(question, failedSql, problem);
		return extractSql(model.complete(instructions(schema), input));
	}

	private String instructions(AiSchema schema) {
		return INSTRUCTIONS.formatted(schema.describe(), String.join(", ", SqlGuard.ALLOWED_FUNCTIONS.stream().sorted().toList()),
				LocalDate.ofInstant(clock.instant(), properties.zone()));
	}

	/** Models often wrap SQL in a markdown block or add a sentence; keep only the query. */
	static String extractSql(String answer) {
		var block = CODE_BLOCK.matcher(answer);
		var sql = block.find() ? block.group(1) : answer;
		return sql.strip();
	}
}
