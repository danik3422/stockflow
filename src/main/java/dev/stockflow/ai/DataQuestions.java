package dev.stockflow.ai;

/**
 * Public API of the AI module: answers a question about the shop's data.
 * <p>
 * A language model turns the question into SQL. Before anything runs, the SQL must be a single
 * SELECT over the {@code ai} views using only allowed functions; it then runs read-only, as a
 * database role that can see nothing else, with a time limit and a row limit. Every question is
 * written to the audit log, answered or not.
 */
public interface DataQuestions {

	int MAX_QUESTION_LENGTH = 500;

	/**
	 * @throws QuestionNotAnswerableException if the model could not produce safe, working SQL
	 * @throws AssistantUnavailableException if the language model cannot be reached
	 */
	DataAnswer ask(String question);
}
