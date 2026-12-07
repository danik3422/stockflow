package dev.stockflow.ai;

import java.util.List;

/**
 * @param sql the query that produced the rows, shown so the user can check it
 * @param rows at most {@code stockflow.ai.max-rows}; {@code truncated} says whether there were more
 * @param summary a short answer in words, or {@code null} if the model could not write one
 */
public record DataAnswer(String question, String sql, List<String> columns, List<List<Object>> rows,
		boolean truncated, String summary) {
}
