package dev.stockflow.ai.internal;

import java.util.List;

record QueryResult(List<String> columns, List<List<Object>> rows, boolean truncated) {
}
